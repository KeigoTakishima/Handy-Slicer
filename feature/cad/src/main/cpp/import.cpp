// PocketCAD: STEP / STL files read into solids (see import.h).
#include "import.h"

#include <cmath>
#include <map>
#include <mutex>
#include <sys/stat.h>

#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeSolid.hxx>
#include <BRepBuilderAPI_MakeVertex.hxx>
#include <BRepBuilderAPI_Sewing.hxx>
#include <BRepGProp.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRep_Builder.hxx>
#include <GProp_GProps.hxx>
#include <IFSelect_ReturnStatus.hxx>
#include <Poly_Triangulation.hxx>
#include <RWStl.hxx>
#include <STEPControl_Reader.hxx>
#include <ShapeFix_Solid.hxx>
#include <ShapeUpgrade_UnifySameDomain.hxx>
#include <Standard_Failure.hxx>
#include <TopExp_Explorer.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Compound.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Shell.hxx>
#include <TopoDS_Solid.hxx>
#include <TopoDS_Vertex.hxx>
#include <TopoDS_Wire.hxx>
#include <gp_Pln.hxx>

namespace pcad {

namespace {

std::string lower(std::string s) {
  for (char& c : s) c = (char)std::tolower((unsigned char)c);
  return s;
}

bool endsWith(const std::string& s, const std::string& e) {
  return s.size() >= e.size() && s.compare(s.size() - e.size(), e.size(), e) == 0;
}

double volumeOf(const TopoDS_Shape& s) {
  GProp_GProps g;
  BRepGProp::VolumeProperties(s, g);
  return g.Mass();
}

// solids of [s]; closed shells (sewn first when the file has loose faces) become solids
TopoDS_Shape solidsOf(const TopoDS_Shape& s) {
  BRep_Builder B;
  TopoDS_Compound c;
  B.MakeCompound(c);
  int n = 0;
  for (TopExp_Explorer ex(s, TopAbs_SOLID); ex.More(); ex.Next()) {
    B.Add(c, ex.Current());
    ++n;
  }
  if (n > 0) return n == 1 ? TopExp_Explorer(c, TopAbs_SOLID).Current() : TopoDS_Shape(c);
  // faces or shells only: sew them, then make solids of the closed shells
  BRepBuilderAPI_Sewing sew(1e-3);
  int faces = 0;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
    sew.Add(ex.Current());
    ++faces;
  }
  if (faces == 0) return TopoDS_Shape();
  sew.Perform();
  TopoDS_Shape sewn = sew.SewedShape();
  for (TopExp_Explorer ex(sewn, TopAbs_SHELL); ex.More(); ex.Next()) {
    TopoDS_Shell sh = TopoDS::Shell(ex.Current());
    if (!sh.Closed()) {
      // BRep_Tool flag may be unset: check free edges by the sewing result
      if (sew.NbFreeEdges() > 0) continue;
    }
    BRepBuilderAPI_MakeSolid ms(sh);
    if (!ms.IsDone()) continue;
    ShapeFix_Solid fix(ms.Solid());
    fix.Perform();
    TopoDS_Shape so = fix.Solid();
    if (volumeOf(so) < 0) so.Reverse();
    B.Add(c, so);
    ++n;
  }
  if (n == 0) return TopoDS_Shape();
  return n == 1 ? TopExp_Explorer(c, TopAbs_SOLID).Current() : TopoDS_Shape(c);
}

TopoDS_Shape readStep(const std::string& path, std::string& err) {
  STEPControl_Reader r;
  if (r.ReadFile(path.c_str()) != IFSelect_RetDone) {
    err = "STEP ファイルを読めませんでした";
    return {};
  }
  if (r.TransferRoots() == 0) {
    err = "STEP ファイルに形状がありません";
    return {};
  }
  TopoDS_Shape s = solidsOf(r.OneShape());
  if (s.IsNull()) err = "STEP ファイルに閉じた立体 (ソリッド) がありません";
  return s;
}

const int kMaxTriangles = 300000;

// a triangle mesh as a solid of flat faces sharing their edges; coplanar triangles are merged afterwards
TopoDS_Shape readStl(const std::string& path, std::string& err) {
  Handle(Poly_Triangulation) t = RWStl::ReadFile(path.c_str());
  if (t.IsNull() || t->NbTriangles() == 0) {
    err = "STL ファイルを読めませんでした";
    return {};
  }
  if (t->NbTriangles() > kMaxTriangles) {
    err = "STL の三角形が多すぎます (" + std::to_string(t->NbTriangles()) + " 個、最大 " + std::to_string(kMaxTriangles) + " 個)";
    return {};
  }
  int nn = t->NbNodes();
  std::vector<TopoDS_Vertex> V(nn + 1);
  auto vert = [&](int i) -> const TopoDS_Vertex& {
    if (V[i].IsNull()) V[i] = BRepBuilderAPI_MakeVertex(t->Node(i)).Vertex();
    return V[i];
  };
  std::map<std::pair<int, int>, std::pair<TopoDS_Edge, int>> E;  // edge and how many faces use it
  auto edge = [&](int a, int b) -> TopoDS_Edge {
    auto key = std::make_pair(std::min(a, b), std::max(a, b));
    auto it = E.find(key);
    if (it == E.end()) {
      TopoDS_Edge e = BRepBuilderAPI_MakeEdge(vert(key.first), vert(key.second)).Edge();
      it = E.emplace(key, std::make_pair(e, 0)).first;
    }
    ++it->second.second;
    TopoDS_Edge e = it->second.first;
    return a < b ? e : TopoDS::Edge(e.Reversed());
  };
  BRep_Builder B;
  TopoDS_Shell sh;
  B.MakeShell(sh);
  int faces = 0;
  for (int i = 1; i <= t->NbTriangles(); ++i) {
    int a, b, c;
    t->Triangle(i).Get(a, b, c);
    if (a == b || b == c || a == c) continue;
    gp_Pnt pa = t->Node(a), pb = t->Node(b), pc = t->Node(c);
    gp_Vec nrm = gp_Vec(pa, pb).Crossed(gp_Vec(pa, pc));
    if (nrm.Magnitude() < 1e-12) continue;  // a sliver
    TopoDS_Wire w;
    B.MakeWire(w);
    B.Add(w, edge(a, b));
    B.Add(w, edge(b, c));
    B.Add(w, edge(c, a));
    w.Closed(true);
    BRepBuilderAPI_MakeFace mf(gp_Pln(pa, gp_Dir(nrm)), w, true);
    if (!mf.IsDone()) continue;
    B.Add(sh, mf.Face());
    ++faces;
  }
  if (faces < 4) {
    err = "STL から立体を作れませんでした";
    return {};
  }
  int open = 0;
  for (auto& e : E)
    if (e.second.second != 2) ++open;
  if (open > 0) {
    // gaps or edges shared by more than two faces: let sewing close what it can
    TopoDS_Shape s = solidsOf(sh);
    if (s.IsNull()) {
      err = "STL が閉じた立体になっていません (すき間や重なりが " + std::to_string(open) + " か所)";
      return {};
    }
    return s;
  }
  sh.Closed(true);
  TopoDS_Solid so;
  B.MakeSolid(so);
  B.Add(so, sh);
  TopoDS_Shape r = so;
  if (volumeOf(r) < 0) r.Reverse();
  // coplanar triangles merged (exactly coplanar only: merging nearly flat ones would bend the faces); kept as
  // triangles when the merged solid is not valid
  try {
    ShapeUpgrade_UnifySameDomain u(r, true, true, false);
    u.Build();
    TopoDS_Shape m = u.Shape();
    if (!m.IsNull() && BRepCheck_Analyzer(m).IsValid()) r = m;
  } catch (...) {
  }
  return r;
}

struct Cached {
  long long mtime = 0, size = 0;
  TopoDS_Shape shape;
  std::string err;
};
std::mutex g_mu;
std::map<std::string, Cached> g_cache;

}  // namespace

TopoDS_Shape loadImport(const std::string& path, std::string& err) {
  struct stat st {};
  if (path.empty() || stat(path.c_str(), &st) != 0) {
    err = "読み込んだファイルが見つかりません";
    return {};
  }
  {
    std::lock_guard<std::mutex> lk(g_mu);
    auto it = g_cache.find(path);
    if (it != g_cache.end() && it->second.mtime == (long long)st.st_mtime && it->second.size == (long long)st.st_size) {
      err = it->second.err;
      return it->second.shape;
    }
  }
  Cached c;
  c.mtime = st.st_mtime;
  c.size = st.st_size;
  std::string p = lower(path);
  try {
    if (endsWith(p, ".step") || endsWith(p, ".stp")) c.shape = readStep(path, c.err);
    else if (endsWith(p, ".stl")) c.shape = readStl(path, c.err);
    else c.err = "STEP (.step / .stp) か STL (.stl) のファイルを選んでください";
  } catch (const Standard_Failure& e) {
    c.err = std::string("ファイルの読み込みに失敗しました: ") + e.what();
    c.shape.Nullify();
  } catch (...) {
    c.err = "ファイルの読み込みに失敗しました";
    c.shape.Nullify();
  }
  std::lock_guard<std::mutex> lk(g_mu);
  if (g_cache.size() > 8) g_cache.clear();
  g_cache[path] = c;
  err = c.err;
  return c.shape;
}

}  // namespace pcad
