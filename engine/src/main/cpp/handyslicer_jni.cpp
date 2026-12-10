// JNI bridge between the Kotlin engine API and libslic3r.
//
// Meshes come in already placed on the bed (world coordinates in mm, bed origin at the
// front-left corner, Z up), as triangle soups: 9 floats per triangle.
#include <jni.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <signal.h>
#include <ucontext.h>
#include <unistd.h>
#include <unwind.h>
#include <cstdio>
#include <cstring>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <exception>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "libslic3r/libslic3r.h"
#include "libslic3r/Model.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"
#include "libslic3r/TriangleMesh.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/Utils.hpp"
#include "libslic3r_version.h"

#include <tbb/global_control.h>

#define LOG_TAG "HandySlicerEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using namespace Slic3r;

namespace {

std::string to_string(JNIEnv *env, jstring s)
{
    if (s == nullptr) return {};
    const char *chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

std::vector<std::string> to_strings(JNIEnv *env, jobjectArray arr)
{
    std::vector<std::string> out;
    if (arr == nullptr) return out;
    const jsize n = env->GetArrayLength(arr);
    out.reserve(n);
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(to_string(env, s));
        env->DeleteLocalRef(s);
    }
    return out;
}

TriangleMesh mesh_from_soup(const float *p, size_t triangles)
{
    indexed_triangle_set its;
    its.vertices.reserve(triangles * 3);
    its.indices.reserve(triangles);
    for (size_t t = 0; t < triangles; ++t) {
        const int base = int(its.vertices.size());
        for (int v = 0; v < 3; ++v) {
            const float *q = p + t * 9 + v * 3;
            its.vertices.emplace_back(q[0], q[1], q[2]);
        }
        its.indices.emplace_back(base, base + 1, base + 2);
    }
    its_merge_vertices(its);
    return TriangleMesh(std::move(its));
}

std::string escape_json(const std::string &s)
{
    std::string out;
    for (char c : s) {
        switch (c) {
        case '"': out += "\\\""; break;
        case '\\': out += "\\\\"; break;
        case '\n': out += "\\n"; break;
        case '\r': break;
        case '\t': out += "\\t"; break;
        default: out += c;
        }
    }
    return out;
}

} // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_version(JNIEnv *env, jclass)
{
    std::string v = std::string("libslic3r ") + SLIC3R_VERSION;
    return env->NewStringUTF(v.c_str());
}

namespace {

// Progress of the slice that is running now (one at a time; the slicer has its own process).
std::atomic<int>    g_percent{0};
std::mutex          g_status_mutex;
std::string         g_status_text;
std::atomic<Print*> g_print{nullptr};

// ---- crash breadcrumbs -------------------------------------------------------------------
// On a native crash the handler below writes where it happened (pc, lr, backtrace as
// module+offset) and the last slicing step to a text file the app attaches to its crash report.
// Offsets are resolved on the PC against the unstripped libhandyslicer.so.
char                 g_crash_path[512] = {0};
volatile const char *g_phase = "idle";
char                 g_last_status[256] = {0};
struct sigaction     g_old_actions[NSIG];

struct Backtrace { uintptr_t *cur; uintptr_t *end; };

_Unwind_Reason_Code unwind_one(_Unwind_Context *ctx, void *arg)
{
    auto *bt = static_cast<Backtrace *>(arg);
    uintptr_t pc = _Unwind_GetIP(ctx);
    if (pc != 0) {
        if (bt->cur == bt->end) return _URC_END_OF_STACK;
        *bt->cur++ = pc;
    }
    return _URC_NO_REASON;
}

void write_frame(int fd, const char *label, uintptr_t pc)
{
    char line[512];
    Dl_info info{};
    if (pc != 0 && dladdr(reinterpret_cast<void *>(pc), &info) && info.dli_fname) {
        const char *base = strrchr(info.dli_fname, '/');
        snprintf(line, sizeof(line), "%s %s+0x%lx\n", label, base ? base + 1 : info.dli_fname,
                 static_cast<unsigned long>(pc - reinterpret_cast<uintptr_t>(info.dli_fbase)));
    } else {
        snprintf(line, sizeof(line), "%s 0x%lx\n", label, static_cast<unsigned long>(pc));
    }
    write(fd, line, strlen(line));
}

void on_crash(int sig, siginfo_t *si, void *uctx)
{
    int fd = g_crash_path[0] ? open(g_crash_path, O_WRONLY | O_CREAT | O_TRUNC, 0644) : -1;
    if (fd >= 0) {
        char line[512];
        snprintf(line, sizeof(line), "signal %d code %d fault_addr %p\nphase: %s\nlast status: %s\n",
                 sig, si ? si->si_code : 0, si ? si->si_addr : nullptr, (const char *) g_phase, g_last_status);
        write(fd, line, strlen(line));
#if defined(__aarch64__)
        auto *uc = static_cast<ucontext_t *>(uctx);
        write_frame(fd, "pc", uintptr_t(uc->uc_mcontext.pc));
        write_frame(fd, "lr", uintptr_t(uc->uc_mcontext.regs[30]));
#endif
        uintptr_t frames[64];
        Backtrace bt{frames, frames + 64};
        _Unwind_Backtrace(unwind_one, &bt);
        for (uintptr_t *f = frames; f != bt.cur; ++f) write_frame(fd, "#", *f);
        close(fd);
    }
    // Hand over to the previous handler (debuggerd), which writes the tombstone and ends the process.
    sigaction(sig, &g_old_actions[sig], nullptr);
}

void install_crash_handler(const std::string &dir)
{
    snprintf(g_crash_path, sizeof(g_crash_path), "%s/native-crash.txt", dir.c_str());
    struct sigaction sa{};
    sa.sa_sigaction = on_crash;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigemptyset(&sa.sa_mask);
    for (int sig : {SIGSEGV, SIGBUS, SIGABRT, SIGILL, SIGFPE})
        sigaction(sig, &sa, &g_old_actions[sig]);
}

jbyteArray to_bytes(JNIEnv *env, const std::string &s)
{
    // Bytes rather than NewStringUTF: messages may hold characters that are not valid "modified UTF-8".
    jbyteArray out = env->NewByteArray(jsize(s.size()));
    env->SetByteArrayRegion(out, 0, jsize(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

} // namespace

extern "C" JNIEXPORT void JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_init(JNIEnv *env, jclass, jstring tempDir, jstring resourcesDir)
{
    set_temporary_dir(to_string(env, tempDir));
    const std::string res = to_string(env, resourcesDir);
    if (!res.empty()) set_resources_dir(res);
    set_data_dir(to_string(env, tempDir));
    install_crash_handler(to_string(env, tempDir));
    // Desktop builds run the slicer with large stacks; give the TBB worker threads the same room.
    static tbb::global_control stack_size(tbb::global_control::thread_stack_size, size_t(16) << 20);
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_progress(JNIEnv *, jclass)
{
    return g_percent.load();
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_statusText(JNIEnv *env, jclass)
{
    std::lock_guard<std::mutex> lock(g_status_mutex);
    return to_bytes(env, g_status_text);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_cancel(JNIEnv *, jclass)
{
    if (Print *p = g_print.load()) p->cancel();
}

// Every print/filament/printer option definition as UTF-8 JSON:
// {"key":{"type":"float","vector":false,"nullable":false,"label":"...","category":"...","tooltip":"...",
//  "sidetext":"...","min":0,"max":100,"mode":0,"multiline":false,"readonly":false,"guiType":0,
//  "enumValues":[...],"enumLabels":[...],"default":"..."}, ...}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_configSchema(JNIEnv *env, jclass)
{
    auto type_name = [](int base) -> const char * {
        switch (base) {
        case coFloat: return "float";
        case coInt: return "int";
        case coString: return "string";
        case coPercent: return "percent";
        case coFloatOrPercent: return "floatOrPercent";
        case coPoint: return "point";
        case coPoint3: return "point3";
        case coBool: return "bool";
        case coEnum: return "enum";
        default: return "other";
        }
    };
    auto num = [](double v) -> std::string {
        if (v <= -1e300 || v >= 1e300) return "null";
        std::ostringstream o;
        o << v;
        return o.str();
    };
    auto list = [](const std::vector<std::string> &v) {
        std::string s = "[";
        for (size_t i = 0; i < v.size(); ++i) {
            if (i) s += ",";
            s += "\"" + escape_json(v[i]) + "\"";
        }
        return s + "]";
    };
    std::ostringstream json;
    json << "{";
    bool first = true;
    for (const auto &[key, def] : print_config_def.options) {
        std::string dflt;
        try {
            const ConfigOption *opt = def.default_value.get();
            if (opt && (int(def.type) & ~int(coVectorType)) == int(coEnum)) {
                // Enum defaults: name them from the definition (some generic enum options carry no key map).
                std::vector<int> ints;
                if (int(def.type) & int(coVectorType)) {
                    if (auto *v = dynamic_cast<const ConfigOptionInts *>(opt)) ints = v->values;
                } else {
                    ints.push_back(opt->getInt());
                }
                for (size_t i = 0; i < ints.size(); ++i) {
                    std::string name = std::to_string(ints[i]);
                    if (def.enum_keys_map) {
                        for (const auto &kv : *def.enum_keys_map)
                            if (kv.second == ints[i]) { name = kv.first; break; }
                    } else if (ints[i] >= 0 && size_t(ints[i]) < def.enum_values.size()) {
                        name = def.enum_values[ints[i]];
                    }
                    if (i) dflt += ",";
                    dflt += name;
                }
            } else if (opt) {
                dflt = opt->serialize();
            }
        } catch (...) {
        }
        if (!first) json << ",";
        first = false;
        json << "\"" << escape_json(key) << "\":{"
             << "\"type\":\"" << type_name(int(def.type) & ~int(coVectorType)) << "\""
             << ",\"vector\":" << ((int(def.type) & int(coVectorType)) ? "true" : "false")
             << ",\"nullable\":" << (def.nullable ? "true" : "false")
             << ",\"label\":\"" << escape_json(def.label) << "\""
             << ",\"fullLabel\":\"" << escape_json(def.full_label) << "\""
             << ",\"category\":\"" << escape_json(def.category) << "\""
             << ",\"tooltip\":\"" << escape_json(def.tooltip) << "\""
             << ",\"sidetext\":\"" << escape_json(def.sidetext) << "\""
             << ",\"min\":" << num(def.min) << ",\"max\":" << num(def.max)
             << ",\"mode\":" << int(def.mode)
             << ",\"multiline\":" << (def.multiline ? "true" : "false")
             << ",\"readonly\":" << (def.readonly ? "true" : "false")
             << ",\"guiType\":" << int(def.gui_type)
             << ",\"enumValues\":" << list(def.enum_values)
             << ",\"enumLabels\":" << list(def.enum_labels)
             << ",\"default\":\"" << escape_json(dflt) << "\"}";
    }
    json << "}";
    return to_bytes(env, json.str());
}

// Slices the given objects and writes G-code to outPath.
// Returns UTF-8 JSON: {"ok":true,...statistics} or {"ok":false,"error":"...","canceled":bool}.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_github_keigotakishima_handyslicer_engine_NativeEngine_slice(
    JNIEnv *env, jclass, jobjectArray names, jobjectArray meshes, jobjectArray profilePaths, jobjectArray configKeys,
    jobjectArray configValues, jstring outPath)
{
    std::ostringstream json;
    // So the crash handler can still run if this thread overflows its stack.
    static thread_local std::vector<char> alt_stack(256 * 1024);
    stack_t ss{};
    ss.ss_sp = alt_stack.data();
    ss.ss_size = alt_stack.size();
    sigaltstack(&ss, nullptr);
    g_percent = 0;
    {
        std::lock_guard<std::mutex> lock(g_status_mutex);
        g_status_text = "Preparing";
    }
    try {
        const std::vector<std::string> object_names = to_strings(env, names);
        const std::vector<std::string> profiles = to_strings(env, profilePaths);
        const std::vector<std::string> keys = to_strings(env, configKeys);
        const std::vector<std::string> values = to_strings(env, configValues);
        const std::string out = to_string(env, outPath);

        g_phase = "config";
        DynamicPrintConfig config = DynamicPrintConfig::full_print_config();
        ConfigSubstitutionContext substitutions(ForwardCompatibilitySubstitutionRule::Enable);
        // Flattened Bambu system profiles, in order: machine, process, filament.
        for (const std::string &path : profiles) {
            std::map<std::string, std::string> key_values;
            std::string reason;
            if (config.load_from_json(path, substitutions, true, key_values, reason) != 0)
                throw Slic3r::RuntimeError("Could not load profile " + path + ": " + reason);
        }
        for (size_t i = 0; i < keys.size() && i < values.size(); ++i)
            config.set_deserialize(keys[i], values[i], substitutions);
        config.normalize_fdm();

        g_phase = "model";
        Model model;
        const jsize n = env->GetArrayLength(meshes);
        for (jsize i = 0; i < n; ++i) {
            auto arr = static_cast<jfloatArray>(env->GetObjectArrayElement(meshes, i));
            const jsize len = env->GetArrayLength(arr);
            jfloat *data = env->GetFloatArrayElements(arr, nullptr);
            TriangleMesh mesh = mesh_from_soup(data, size_t(len) / 9);
            env->ReleaseFloatArrayElements(arr, data, JNI_ABORT);
            env->DeleteLocalRef(arr);

            const std::string name = i < jsize(object_names.size()) ? object_names[i] : "object";
            ModelObject *object = model.add_object();
            object->name = name;
            object->add_volume(std::move(mesh), ModelVolumeType::MODEL_PART, false);
            object->add_instance();
        }

        Print print;
        print.set_status_callback([](const PrintBase::SlicingStatus &s) {
            if (s.percent >= 0) g_percent = std::min(100, s.percent);
            if (!s.text.empty()) {
                std::lock_guard<std::mutex> lock(g_status_mutex);
                g_status_text = s.text;
                snprintf(g_last_status, sizeof(g_last_status), "%d%% %s", s.percent, s.text.c_str());
            }
        });
        print.set_cancel_callback([]() {});
        g_print = &print;
        struct ResetPrint { ~ResetPrint() { g_print = nullptr; } } reset_print;

        g_phase = "apply";
        print.apply(model, config);
        std::vector<StringObjectException> warnings;
        g_phase = "validate";
        StringObjectException err = print.validate(&warnings);
        if (!err.string.empty())
            throw Slic3r::RuntimeError(err.string);

        LOGI("slicing %d object(s)", int(n));
        g_phase = "process";
        print.process();

        GCodeProcessorResult result;
        g_phase = "export_gcode";
        print.export_gcode(out, &result, nullptr);
        g_percent = 100;
        g_phase = "done";

        const PrintStatistics &stats = print.print_statistics();
        json << "{\"ok\":true"
             << ",\"layers\":" << (print.objects().empty() ? 0 : print.objects().front()->layer_count())
             << ",\"time\":\"" << escape_json(stats.estimated_normal_print_time) << "\""
             << ",\"filament_mm\":" << stats.total_used_filament
             << ",\"filament_g\":" << stats.total_weight
             << ",\"warnings\":" << warnings.size()
             << "}";
    } catch (const CanceledException &) {
        json.str("");
        json << "{\"ok\":false,\"canceled\":true,\"error\":\"canceled\"}";
    } catch (const std::exception &e) {
        LOGE("slice failed: %s", e.what());
        json.str("");
        json << "{\"ok\":false,\"error\":\"" << escape_json(e.what()) << "\"}";
    } catch (...) {
        json.str("");
        json << "{\"ok\":false,\"error\":\"unknown error\"}";
    }
    return to_bytes(env, json.str());
}
