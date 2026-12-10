// JNI bridge: dev.pocketcad.core.NativeCad
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <map>
#include <vector>
#include <mutex>
#include <string>

#include <TopLoc_Location.hxx>

#include "cad_core.h"
#include "measure.h"
#include "assembly.h"

namespace {
std::mutex g_mu;
std::map<jlong, TopoDS_Shape> g_shapes;
std::map<jlong, std::vector<TopoDS_Shape>> g_tools;
std::map<jlong, std::vector<int>> g_owners;
jlong g_next = 1;
std::string g_lastError;
int g_lastErrorFeature = -1;

std::string toStd(JNIEnv* env, jstring s) {
  if (!s) return "";
  const char* c = env->GetStringUTFChars(s, nullptr);
  std::string out(c);
  env->ReleaseStringUTFChars(s, c);
  return out;
}

jstring toJ(JNIEnv* env, const std::string& s) { return env->NewStringUTF(s.c_str()); }

bool getShape(jlong h, TopoDS_Shape& out) {
  std::lock_guard<std::mutex> lk(g_mu);
  auto it = g_shapes.find(h);
  if (it == g_shapes.end()) return false;
  out = it->second;
  return true;
}

jfloatArray toFloatArray(JNIEnv* env, const std::vector<float>& v) {
  jfloatArray arr = env->NewFloatArray((jsize)v.size());
  if (!v.empty()) env->SetFloatArrayRegion(arr, 0, (jsize)v.size(), v.data());
  return arr;
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_dev_pocketcad_core_NativeCad_build(JNIEnv* env, jclass, jstring spec) {
  pcad::BuildResult r = pcad::build(toStd(env, spec));
  std::lock_guard<std::mutex> lk(g_mu);
  if (!r.ok) {
    g_lastError = r.error;
    g_lastErrorFeature = r.errorFeature;
    return 0;
  }
  g_lastError.clear();
  g_lastErrorFeature = -1;
  jlong h = g_next++;
  g_shapes[h] = r.shape;
  g_tools[h] = r.tools;
  g_owners[h] = r.faceOwner;
  return h;
}

JNIEXPORT jstring JNICALL Java_dev_pocketcad_core_NativeCad_lastError(JNIEnv* env, jclass) {
  std::lock_guard<std::mutex> lk(g_mu);
  return toJ(env, g_lastError);
}

JNIEXPORT jint JNICALL Java_dev_pocketcad_core_NativeCad_lastErrorFeature(JNIEnv*, jclass) {
  std::lock_guard<std::mutex> lk(g_mu);
  return g_lastErrorFeature;
}

JNIEXPORT void JNICALL Java_dev_pocketcad_core_NativeCad_release(JNIEnv*, jclass, jlong h) {
  std::lock_guard<std::mutex> lk(g_mu);
  g_shapes.erase(h);
  g_tools.erase(h);
  g_owners.erase(h);
}

bool getTool(jlong h, int i, TopoDS_Shape& out) {
  std::lock_guard<std::mutex> lk(g_mu);
  auto it = g_tools.find(h);
  if (it == g_tools.end() || i < 0 || i >= (int)it->second.size() || it->second[i].IsNull()) return false;
  out = it->second[i];
  return true;
}

// the edges of feature i's own shape, numbered as references use them: [n, mid xyz, n points xyz] per edge
JNIEXPORT jfloatArray JNICALL Java_dev_pocketcad_core_NativeCad_toolEdges(JNIEnv* env, jclass, jlong h, jint i) {
  TopoDS_Shape s;
  std::vector<float> v;
  if (getTool(h, i, s)) {
    try {
      v = pcad::edgeList(s);
    } catch (...) {
    }
  }
  return toFloatArray(env, v);
}

// the flat faces of feature i's own shape, numbered as references use them
JNIEXPORT jfloatArray JNICALL Java_dev_pocketcad_core_NativeCad_toolFaces(JNIEnv* env, jclass, jlong h, jint i) {
  TopoDS_Shape s;
  std::vector<float> v;
  if (getTool(h, i, s)) {
    try {
      v = pcad::toolFaceList(s);
    } catch (...) {
    }
  }
  return toFloatArray(env, v);
}

// [xmin ymin zmin xmax ymax zmax volume area solids faces valid]
JNIEXPORT jdoubleArray JNICALL Java_dev_pocketcad_core_NativeCad_info(JNIEnv* env, jclass, jlong h) {
  TopoDS_Shape s;
  double out[11] = {0};
  if (getShape(h, s)) {
    pcad::ShapeInfo i = pcad::info(s);
    for (int k = 0; k < 6; ++k) out[k] = i.bbox[k];
    out[6] = i.volume;
    out[7] = i.area;
    out[8] = i.solids;
    out[9] = i.faces;
    out[10] = i.valid ? 1 : 0;
  }
  jdoubleArray arr = env->NewDoubleArray(11);
  env->SetDoubleArrayRegion(arr, 0, 11, out);
  return arr;
}

// returns Object[]{ float[] tris, float[] edges }
JNIEXPORT jobjectArray JNICALL Java_dev_pocketcad_core_NativeCad_mesh(JNIEnv* env, jclass, jlong h,
                                                                     jdouble lin, jdouble ang) {
  TopoDS_Shape s;
  pcad::MeshData md;
  std::vector<int> owners;
  {
    std::lock_guard<std::mutex> lk(g_mu);
    auto it = g_owners.find(h);
    if (it != g_owners.end()) owners = it->second;
  }
  if (getShape(h, s)) {
    try {
      md = pcad::mesh(s, lin, ang, owners.empty() ? nullptr : &owners);
    } catch (...) {
    }
  }
  jclass fa = env->FindClass("[F");
  // 1.54 a third array: per triangle the feature that made it
  jobjectArray out = env->NewObjectArray(3, fa, nullptr);
  env->SetObjectArrayElement(out, 0, toFloatArray(env, md.tris));
  env->SetObjectArrayElement(out, 1, toFloatArray(env, md.edges));
  env->SetObjectArrayElement(out, 2, toFloatArray(env, md.owners));
  return out;
}

// edges for picking: per edge [n, mid xyz, n points xyz]
JNIEXPORT jfloatArray JNICALL Java_dev_pocketcad_core_NativeCad_edges(JNIEnv* env, jclass, jlong h) {
  TopoDS_Shape s;
  std::vector<float> v;
  if (getShape(h, s)) {
    try {
      v = pcad::edgeList(s);
    } catch (...) {
    }
  }
  return toFloatArray(env, v);
}

// flat faces: per face [nx ny nz, cx cy cz, loops, per loop: n, n points xyz]
JNIEXPORT jfloatArray JNICALL Java_dev_pocketcad_core_NativeCad_faces(JNIEnv* env, jclass, jlong h) {
  TopoDS_Shape s;
  std::vector<float> v;
  if (getShape(h, s)) {
    try {
      v = pcad::faceList(s);
    } catch (...) {
    }
  }
  return toFloatArray(env, v);
}

JNIEXPORT jstring JNICALL Java_dev_pocketcad_core_NativeCad_exportStep(JNIEnv* env, jclass, jlong h,
                                                                      jstring path) {
  TopoDS_Shape s;
  if (!getShape(h, s)) return toJ(env, "形状がありません");
  return toJ(env, pcad::exportStep(s, toStd(env, path)));
}

// アセンブリの拘束: the face nearest a point: [type, origin xyz, direction xyz, radius]
JNIEXPORT jdoubleArray JNICALL Java_dev_pocketcad_core_NativeCad_faceInfo(JNIEnv* env, jclass, jlong h, jdouble x, jdouble y, jdouble z) {
  TopoDS_Shape s;
  std::vector<double> v(8, 0.0);
  if (getShape(h, s)) v = pcad::faceInfo(s, x, y, z);
  jdoubleArray arr = env->NewDoubleArray((jsize)v.size());
  env->SetDoubleArrayRegion(arr, 0, (jsize)v.size(), v.data());
  return arr;
}

// 1.32 拘束: the face / edge picked near a point and its highlight (see measure.h)
JNIEXPORT jdoubleArray JNICALL Java_dev_pocketcad_core_NativeCad_pickInfo(JNIEnv* env, jclass, jlong h, jdouble x, jdouble y, jdouble z,
                                                                        jdouble tol, jint filter) {
  TopoDS_Shape s;
  std::vector<double> v(11, 0.0);
  if (getShape(h, s)) v = pcad::pickInfo(s, x, y, z, tol, filter);
  jdoubleArray arr = env->NewDoubleArray((jsize)v.size());
  env->SetDoubleArrayRegion(arr, 0, (jsize)v.size(), v.data());
  return arr;
}

// 計測: picks [type, x, y, z]... -> JSON
JNIEXPORT jstring JNICALL Java_dev_pocketcad_core_NativeCad_measure(JNIEnv* env, jclass, jlong h, jdoubleArray picks) {
  TopoDS_Shape s;
  if (!getShape(h, s)) return toJ(env, "{\"error\":\"形状がありません\"}");
  std::vector<double> a(env->GetArrayLength(picks));
  env->GetDoubleArrayRegion(picks, 0, (jsize)a.size(), a.data());
  std::vector<std::array<double, 4>> ps;
  for (size_t i = 0; i + 3 < a.size(); i += 4) ps.push_back({a[i], a[i + 1], a[i + 2], a[i + 3]});
  return toJ(env, pcad::measureJson(s, ps));
}

JNIEXPORT jstring JNICALL Java_dev_pocketcad_core_NativeCad_exportStl(JNIEnv* env, jclass, jlong h,
                                                                     jstring path) {
  TopoDS_Shape s;
  if (!getShape(h, s)) return toJ(env, "形状がありません");
  return toJ(env, pcad::exportStl(s, toStd(env, path)));
}

namespace {
std::vector<pcad::Mat34> matsOf(JNIEnv* env, jdoubleArray m) {
  std::vector<double> a(env->GetArrayLength(m));
  env->GetDoubleArrayRegion(m, 0, (jsize)a.size(), a.data());
  std::vector<pcad::Mat34> out;
  for (size_t i = 0; i + 11 < a.size(); i += 12) {
    pcad::Mat34 x;
    for (int k = 0; k < 12; ++k) x[k] = a[i + k];
    out.push_back(x);
  }
  return out;
}
}  // namespace

// an assembly as one shape: the parts [handles] placed by [mats] (12 per part); a new handle, 0 on error
JNIEXPORT jlong JNICALL Java_dev_pocketcad_core_NativeCad_assemble(JNIEnv* env, jclass, jlongArray handles, jdoubleArray mats) {
  std::vector<jlong> hs(env->GetArrayLength(handles));
  env->GetLongArrayRegion(handles, 0, (jsize)hs.size(), hs.data());
  std::vector<TopoDS_Shape> shapes;
  for (jlong h : hs) { TopoDS_Shape s; getShape(h, s); shapes.push_back(s); }
  TopoDS_Shape c;
  try {
    c = pcad::assemble(shapes, matsOf(env, mats));
  } catch (...) {
    return 0;
  }
  std::lock_guard<std::mutex> lk(g_mu);
  jlong h = g_next++;
  g_shapes[h] = c;
  return h;
}

// STEP of an assembly: parts [handles] named [names], instances [instPart] placed by [mats]; "" or an error
JNIEXPORT jstring JNICALL Java_dev_pocketcad_core_NativeCad_exportStepAssembly(JNIEnv* env, jclass, jlongArray handles,
    jobjectArray names, jintArray instPart, jdoubleArray mats, jstring asmName, jstring path) {
  std::vector<jlong> hs(env->GetArrayLength(handles));
  env->GetLongArrayRegion(handles, 0, (jsize)hs.size(), hs.data());
  std::vector<TopoDS_Shape> shapes;
  std::vector<std::string> nm;
  for (size_t i = 0; i < hs.size(); ++i) {
    TopoDS_Shape s;
    getShape(hs[i], s);
    shapes.push_back(s);
    jstring js = (jstring)env->GetObjectArrayElement(names, (jsize)i);
    nm.push_back(toStd(env, js));
    env->DeleteLocalRef(js);
  }
  std::vector<jint> ip(env->GetArrayLength(instPart));
  env->GetIntArrayRegion(instPart, 0, (jsize)ip.size(), ip.data());
  std::vector<int> inst(ip.begin(), ip.end());
  return toJ(env, pcad::exportStepAssembly(shapes, nm, inst, matsOf(env, mats), toStd(env, asmName), toStd(env, path)));
}

}  // extern "C"
