#include "cad_core.h"
#include "import.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <map>
#include <sstream>

#include <BRepAdaptor_Curve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <GC_MakeArcOfCircle.hxx>
#include <gp_Circ.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepClass_FaceClassifier.hxx>
#include <BRepFilletAPI_MakeChamfer.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepGProp.hxx>
#include <BRepLib_ToolTriangulatedShape.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <Geom_BezierCurve.hxx>
#include <NCollection_Array1.hxx>
#include <BRepOffsetAPI_MakePipeShell.hxx>
#include <gp_Ax3.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCone.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeRevol.hxx>
#include <BRepPrimAPI_MakeSphere.hxx>
#include <BRepPrimAPI_MakeTorus.hxx>
#include <BRep_Tool.hxx>
#include <BRepTools.hxx>
#include <BRepTools_WireExplorer.hxx>
#include <TopoDS_Wire.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <Interface_Static.hxx>
#include <Poly_PolygonOnTriangulation.hxx>
#include <Poly_Triangulation.hxx>
#include <STEPControl_Writer.hxx>
#include <ShapeUpgrade_UnifySameDomain.hxx>
#include <Standard_Failure.hxx>
#include <TopExp.hxx>
#include <TopLoc_Location.hxx>
#include <TopExp_Explorer.hxx>
#include <NCollection_IndexedDataMap.hxx>
#include <NCollection_IndexedMap.hxx>
#include <NCollection_DataMap.hxx>
#include <BRepTools_History.hxx>
#include <NCollection_List.hxx>
#include <TopTools_ShapeMapHasher.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <gp_Ax2.hxx>
#include <gp_Pln.hxx>
#include <gp_Trsf.hxx>

namespace pcad {
namespace {

using ShapeList = NCollection_List<TopoDS_Shape>;
using EdgeFaceMap = NCollection_IndexedDataMap<TopoDS_Shape, ShapeList, TopTools_ShapeMapHasher>;

const double kPi = 3.14159265358979323846;

struct Feature {
  std::string type;
  std::map<std::string, double> num;
  std::map<std::string, std::string> str;

  double n(const std::string& k, double def = 0) const {
    auto it = num.find(k);
    return it == num.end() ? def : it->second;
  }
  std::string s(const std::string& k, const std::string& def = "") const {
    auto it = str.find(k);
    return it == str.end() ? def : it->second;
  }
};

struct UserError {
  std::string msg;
};

// 1.54 which feature made each face of the part: carried through every step by the step's history
using OwnerMap = NCollection_DataMap<TopoDS_Shape, int, TopTools_ShapeMapHasher>;

struct HistoryOf {
  occ::handle<BRepTools_History> h;
  const ShapeList& Modified(const TopoDS_Shape& s) { return h->Modified(s); }
  bool IsDeleted(const TopoDS_Shape& s) { return h->IsRemoved(s); }
};

// the faces of [result]: those coming from a face already known keep its owner, the new ones are [mine]'s
template <class Algo>
void carry(OwnerMap* own, Algo& a, const TopoDS_Shape& result, int mine) {
  if (!own) return;
  try {
    OwnerMap traced;
    for (OwnerMap::Iterator it(*own); it.More(); it.Next()) {
      const ShapeList& mod = a.Modified(it.Key());
      if (!mod.IsEmpty()) {
        for (ShapeList::Iterator m(mod); m.More(); m.Next())
          if (!traced.IsBound(m.Value())) traced.Bind(m.Value(), it.Value());
      } else if (!a.IsDeleted(it.Key()) && !traced.IsBound(it.Key())) {
        traced.Bind(it.Key(), it.Value());
      }
    }
    OwnerMap next;
    for (TopExp_Explorer ex(result, TopAbs_FACE); ex.More(); ex.Next()) {
      const int* o = traced.Seek(ex.Current());
      next.Bind(ex.Current(), o ? *o : mine);
    }
    *own = next;
  } catch (...) {
  }
}

// a step without a history (a new shape): all its faces are [mine]'s
void claim(OwnerMap* own, const TopoDS_Shape& result, int mine) {
  if (!own) return;
  own->Clear();
  for (TopExp_Explorer ex(result, TopAbs_FACE); ex.More(); ex.Next()) own->Bind(ex.Current(), mine);
}

std::vector<std::string> split(const std::string& s, char c) {
  std::vector<std::string> out;
  std::string cur;
  for (char ch : s) {
    if (ch == c) {
      out.push_back(cur);
      cur.clear();
    } else {
      cur.push_back(ch);
    }
  }
  out.push_back(cur);
  return out;
}

std::string trim(const std::string& s) {
  size_t a = s.find_first_not_of(" \t\r\n");
  if (a == std::string::npos) return "";
  size_t b = s.find_last_not_of(" \t\r\n");
  return s.substr(a, b - a + 1);
}

bool parseNumber(const std::string& v, double& out) {
  if (v.empty()) return false;
  char* end = nullptr;
  out = std::strtod(v.c_str(), &end);
  return end && *end == '\0';
}

std::vector<Feature> parseSpec(const std::string& spec) {
  std::vector<Feature> feats;
  std::istringstream in(spec);
  std::string line;
  while (std::getline(in, line)) {
    line = trim(line);
    if (line.empty() || line[0] == '#') continue;
    auto parts = split(line, '|');
    Feature f;
    f.type = trim(parts[0]);
    for (size_t i = 1; i < parts.size(); ++i) {
      auto kv = trim(parts[i]);
      auto eq = kv.find('=');
      if (eq == std::string::npos) continue;
      std::string k = trim(kv.substr(0, eq));
      std::string v = trim(kv.substr(eq + 1));
      double d;
      if (parseNumber(v, d))
        f.num[k] = d;
      else
        f.str[k] = v;
    }
    feats.push_back(f);
  }
  return feats;
}

void requirePositive(double v, const char* label) {
  if (!(v > 0)) throw UserError{std::string(label) + " は 0 より大きくしてください"};
}

Bnd_Box bounds(const TopoDS_Shape& s) {
  Bnd_Box b;
  BRepBndLib::AddOptimal(s, b, false, false);
  return b;
}

TopoDS_Shape unify(const TopoDS_Shape& s, OwnerMap* own = nullptr) {
  // many faces (an imported mesh): merging them is slow and they were merged when read
  int nf = 0;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More() && nf <= 3000; ex.Next()) ++nf;
  if (nf > 3000) return s;
  try {
    ShapeUpgrade_UnifySameDomain u(s, true, true, false);
    u.Build();
    if (own) { HistoryOf h{u.History()}; carry(own, h, u.Shape(), -1); }
    return u.Shape();
  } catch (...) {
    return s;
  }
}

int countSolids(const TopoDS_Shape& s) {
  int n = 0;
  for (TopExp_Explorer e(s, TopAbs_SOLID); e.More(); e.Next()) ++n;
  return n;
}

// ---- primitive construction (local coordinates, reference = bottom center) ----

TopoDS_Shape makePolygonPrism(int sides, double dia, double h) {
  if (sides < 3) throw UserError{"辺の数は 3 以上にしてください"};
  BRepBuilderAPI_MakePolygon poly;
  double r = dia / 2.0;
  for (int i = 0; i < sides; ++i) {
    double a = 2 * kPi * i / sides + kPi / 2;
    poly.Add(gp_Pnt(r * std::cos(a), r * std::sin(a), 0));
  }
  poly.Close();
  TopoDS_Face face = BRepBuilderAPI_MakeFace(poly.Wire());
  return BRepPrimAPI_MakePrism(face, gp_Vec(0, 0, h)).Shape();
}

TopoDS_Shape makeSlot(double len, double wid, double h) {
  // rounded slot along X, total length len, width wid
  if (len < wid) throw UserError{"長穴の長さは幅以上にしてください"};
  double r = wid / 2.0;
  double straight = len - wid;
  TopoDS_Shape shape;
  if (straight <= 1e-9) {
    shape = BRepPrimAPI_MakeCylinder(r, h).Shape();
  } else {
    TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Pnt(-straight / 2, -r, 0), straight, wid, h).Shape();
    TopoDS_Shape c1 =
        BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(-straight / 2, 0, 0), gp::DZ()), r, h).Shape();
    TopoDS_Shape c2 =
        BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(straight / 2, 0, 0), gp::DZ()), r, h).Shape();
    shape = BRepAlgoAPI_Fuse(BRepAlgoAPI_Fuse(box, c1).Shape(), c2).Shape();
    shape = unify(shape);
  }
  return shape;
}

// free outline "x,y;x,y;..." (closed) pushed up by h
TopoDS_Shape makeSketchPrism(const std::string& pts, double h) {
  BRepBuilderAPI_MakePolygon poly;
  int n = 0;
  double px = 1e300, py = 1e300;
  for (const std::string& q : split(pts, ';')) {
    auto xy = split(q, ',');
    double x, y;
    if (xy.size() != 2 || !parseNumber(trim(xy[0]), x) || !parseNumber(trim(xy[1]), y)) continue;
    if (std::fabs(x - px) < 1e-6 && std::fabs(y - py) < 1e-6) continue;
    poly.Add(gp_Pnt(x, y, 0));
    px = x;
    py = y;
    ++n;
  }
  if (n < 3) throw UserError{"スケッチは 3 点以上にしてください"};
  poly.Close();
  if (!poly.IsDone()) throw UserError{"スケッチの形を作れません"};
  BRepBuilderAPI_MakeFace mf(poly.Wire(), true);
  if (!mf.IsDone()) throw UserError{"スケッチの形を作れません (辺が交差していないか確認してください)"};
  return BRepPrimAPI_MakePrism(mf.Face(), gp_Vec(0, 0, h)).Shape();
}

// one closed loop of a sketch profile, pushed up by h:
// "x,y;..." lines from each point, "x,y,mx,my" an arc from x,y through mx,my, or "c,cx,cy,r" a circle
TopoDS_Face makeLoopFace(const std::string& loop) {
  TopoDS_Wire wire;
  auto first = split(loop, ',');
  if (!first.empty() && trim(first[0]) == "c") {
    double cx, cy, r;
    if (first.size() != 4 || !parseNumber(trim(first[1]), cx) || !parseNumber(trim(first[2]), cy) ||
        !parseNumber(trim(first[3]), r) || !(r > 0))
      throw UserError{"スケッチの円を読めません"};
    gp_Circ c(gp_Ax2(gp_Pnt(cx, cy, 0), gp::DZ()), r);
    wire = BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(c).Edge()).Wire();
  } else {
    struct Seg { gp_Pnt p; bool arc; gp_Pnt m; };
    std::vector<Seg> segs;
    for (const std::string& q : split(loop, ';')) {
      auto t = split(q, ',');
      double v[4];
      if (t.size() != 2 && t.size() != 4) throw UserError{"スケッチを読めません"};
      for (size_t i = 0; i < t.size(); ++i)
        if (!parseNumber(trim(t[i]), v[i])) throw UserError{"スケッチを読めません"};
      segs.push_back({gp_Pnt(v[0], v[1], 0), t.size() == 4, t.size() == 4 ? gp_Pnt(v[2], v[3], 0) : gp_Pnt()});
    }
    if (segs.size() < 2) throw UserError{"閉じていないスケッチがあります"};
    BRepBuilderAPI_MakeWire mw;
    for (size_t i = 0; i < segs.size(); ++i) {
      const gp_Pnt& a = segs[i].p;
      const gp_Pnt& b = segs[(i + 1) % segs.size()].p;
      if (segs[i].arc) {
        GC_MakeArcOfCircle arc(a, segs[i].m, b);
        if (!arc.IsDone()) throw UserError{"スケッチの円弧を作れません"};
        mw.Add(BRepBuilderAPI_MakeEdge(arc.Value()).Edge());
      } else {
        if (a.Distance(b) < 1e-7) continue;
        mw.Add(BRepBuilderAPI_MakeEdge(a, b).Edge());
      }
    }
    if (!mw.IsDone()) throw UserError{"スケッチの形を作れません"};
    wire = mw.Wire();
  }
  BRepBuilderAPI_MakeFace mf(wire, true);
  if (!mf.IsDone()) throw UserError{"スケッチの形を作れません (線が交差していないか確認してください)"};
  return mf.Face();
}

TopoDS_Shape makeLoopPrism(const std::string& loop, double h) {
  return BRepPrimAPI_MakePrism(makeLoopFace(loop), gp_Vec(0, 0, h)).Shape();
}

// a closed loop turned about the axis (x1,y1)-(x2,y2) in its plane by deg (360 = all the way round)
TopoDS_Shape makeLoopRevol(const std::string& loop, const gp_Ax1& ax, double deg) {
  TopoDS_Face face = makeLoopFace(loop);
  if (std::fabs(deg) >= 359.999) return BRepPrimAPI_MakeRevol(face, ax).Shape();
  return BRepPrimAPI_MakeRevol(face, ax, deg * kPi / 180.0).Shape();
}

// sketch profiles (as for makeProfilePrism) turned about an axis "x1,y1,x2,y2" in the sketch plane
TopoDS_Shape makeProfileRevol(const std::string& prof, const std::string& axis, double deg) {
  auto a = split(axis, ',');
  double v[4];
  if (a.size() != 4) throw UserError{"回転の軸がありません"};
  for (int i = 0; i < 4; ++i)
    if (!parseNumber(trim(a[i]), v[i])) throw UserError{"回転の軸を読めません"};
  gp_Vec dir(v[2] - v[0], v[3] - v[1], 0);
  if (dir.Magnitude() < 1e-9) throw UserError{"回転の軸の長さが 0 です"};
  gp_Ax1 ax(gp_Pnt(v[0], v[1], 0), gp_Dir(dir));
  TopoDS_Shape out;
  bool has = false;
  for (const std::string& reg : split(prof, '/')) {
    if (trim(reg).empty()) continue;
    auto loops = split(reg, '&');
    TopoDS_Shape solid = makeLoopRevol(loops[0], ax, deg);
    for (size_t i = 1; i < loops.size(); ++i) solid = BRepAlgoAPI_Cut(solid, makeLoopRevol(loops[i], ax, deg)).Shape();
    out = has ? BRepAlgoAPI_Fuse(out, solid).Shape() : solid;
    has = true;
  }
  if (!has) throw UserError{"回転させる閉じた形 (プロファイル) がありません"};
  return unify(out);
}

// 1.60 スイープ ---------------------------------------------------------------
// a sketch plane "ox,oy,oz,ux,uy,uz,vx,vy,vz" (world): the displacement from the XY plane onto it, and its normal
gp_Trsf planeTrsf(const std::string& pl, gp_Dir* normal = nullptr) {
  auto t = split(pl, ',');
  double v[9];
  if (t.size() != 9) throw UserError{"スケッチの面を読めません"};
  for (int i = 0; i < 9; ++i)
    if (!parseNumber(trim(t[i]), v[i])) throw UserError{"スケッチの面を読めません"};
  gp_Vec u(v[3], v[4], v[5]), w(v[6], v[7], v[8]);
  gp_Vec n = u.Crossed(w);
  if (u.Magnitude() < 1e-9 || n.Magnitude() < 1e-9) throw UserError{"スケッチの面を読めません"};
  gp_Ax3 ax(gp_Pnt(v[0], v[1], v[2]), gp_Dir(n), gp_Dir(u));
  if (normal) *normal = gp_Dir(n);
  gp_Trsf tr;
  tr.SetDisplacement(gp_Ax3(gp::XOY()), ax);
  return tr;
}

// a profile loop laid on its plane (world)
TopoDS_Face placedFace(const std::string& loop, const gp_Trsf& onPlane) {
  return TopoDS::Face(BRepBuilderAPI_Transform(makeLoopFace(loop), onPlane, true).Shape());
}

gp_Pnt sectionCentre(const TopoDS_Face& f) {
  GProp_GProps g;
  BRepGProp::SurfaceProperties(f, g);
  return g.CentreOfMass();
}

// the S curve from a (leaving along ta) to b (arriving along tb): a cubic Bézier whose inner poles are k times
// the distance from the ends (k = 0: a straight line)
TopoDS_Wire sCurve(const gp_Pnt& a, const gp_Vec& ta, const gp_Pnt& b, const gp_Vec& tb, double k) {
  double L = a.Distance(b);
  if (L < 1e-6) throw UserError{"入口と出口の断面が同じ位置にあります"};
  if (k < 1e-6) return BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(a, b).Edge()).Wire();
  NCollection_Array1<gp_Pnt> poles(1, 4);
  poles(1) = a;
  poles(2) = a.Translated(ta * (k * L));
  poles(3) = b.Translated(tb * (-k * L));
  poles(4) = b;
  Handle(Geom_BezierCurve) c = new Geom_BezierCurve(poles);
  return BRepBuilderAPI_MakeWire(BRepBuilderAPI_MakeEdge(c).Edge()).Wire();
}

// the outer wire of a face, turned so that it goes round the way of travel t (both ends alike, so it does not twist)
TopoDS_Wire sectionWire(const TopoDS_Face& f, const gp_Dir& n, const gp_Vec& t) {
  TopoDS_Wire w = BRepTools::OuterWire(f);
  if (gp_Vec(n).Dot(t) < 0) w.Reverse();
  return w;
}

// one section at each end of the spine; without a good pipe, a straight loft between them
TopoDS_Shape pipe2(const TopoDS_Wire& wa, const TopoDS_Wire& wb, const TopoDS_Wire& spine) {
  TopoDS_Shape out;
  try {
    BRepOffsetAPI_MakePipeShell ps(spine);
    ps.SetMode(false);  // corrected Frenet: no flip where the S turns over
    ps.Add(wa, false, false);
    ps.Add(wb, false, false);
    ps.Build();
    if (ps.IsDone() && ps.MakeSolid()) out = ps.Shape();
  } catch (const Standard_Failure&) {
    out.Nullify();
  }
  if (out.IsNull() || !BRepCheck_Analyzer(out).IsValid()) {
    BRepOffsetAPI_ThruSections loft(true, false);
    loft.AddWire(wa);
    loft.AddWire(wb);
    loft.Build();
    if (!loft.IsDone()) throw UserError{"スイープできませんでした (断面の形・大きさや S字の強さを確認してください)"};
    out = loft.Shape();
  }
  GProp_GProps g;
  BRepGProp::VolumeProperties(out, g);
  if (std::fabs(g.Mass()) < 1e-9) throw UserError{"スイープの結果が空です"};
  if (g.Mass() < 0) out.Reverse();
  return out;
}

// 入口 profiles (prof on plane spl) to 出口 profiles (prof2 on spl2): region i to region i, each along its own S curve
TopoDS_Shape makeSweep(const Feature& f) {
  gp_Dir n1, n2;
  gp_Trsf t1 = planeTrsf(f.s("spl"), &n1);
  gp_Trsf t2 = planeTrsf(f.s("spl2"), &n2);
  auto regions = [](const std::string& p) {
    std::vector<std::string> r;
    for (const std::string& q : split(p, '/')) if (!trim(q).empty()) r.push_back(q);
    return r;
  };
  auto r1 = regions(f.s("prof")), r2 = regions(f.s("prof2"));
  if (r1.empty()) throw UserError{"入口の断面 (閉じた形) がありません"};
  if (r2.empty()) throw UserError{"出口の断面がありません。入口とは別のスケッチに閉じた形を描いて、出口に選んでください"};
  if (r1.size() != r2.size()) throw UserError{"入口と出口の断面の数をそろえてください"};
  double k = f.n("s", 50) / 100.0;
  if (k < 0) throw UserError{"S字の強さは 0 以上にしてください"};
  TopoDS_Shape out;
  bool has = false;
  for (size_t i = 0; i < r1.size(); ++i) {
    auto l1 = split(r1[i], '&'), l2 = split(r2[i], '&');
    if (l1.size() != l2.size()) throw UserError{"入口と出口の断面の穴の数をそろえてください"};
    TopoDS_Face fa = placedFace(l1[0], t1), fb = placedFace(l2[0], t2);
    gp_Pnt ca = sectionCentre(fa), cb = sectionCentre(fb);
    // each end leaves / is reached square to its sketch, the way that heads for the other end
    gp_Vec d(ca, cb);
    gp_Vec ta(n1), tb(n2);
    if (ta.Dot(d) < 0) ta.Reverse();
    if (tb.Dot(d) < 0) tb.Reverse();
    TopoDS_Wire spine = sCurve(ca, ta, cb, tb, k);
    TopoDS_Shape solid = pipe2(sectionWire(fa, n1, ta), sectionWire(fb, n2, tb), spine);
    for (size_t h = 1; h < l1.size(); ++h) {
      TopoDS_Face ha = placedFace(l1[h], t1), hb = placedFace(l2[h], t2);
      solid = BRepAlgoAPI_Cut(solid, pipe2(sectionWire(ha, n1, ta), sectionWire(hb, n2, tb), spine)).Shape();
    }
    out = has ? BRepAlgoAPI_Fuse(out, solid).Shape() : solid;
    has = true;
  }
  return unify(out);
}

// sketch profiles: regions "/", loops "&" (outer first, then holes)
TopoDS_Shape makeProfilePrism(const std::string& prof, double h) {
  TopoDS_Shape out;
  bool has = false;
  for (const std::string& reg : split(prof, '/')) {
    if (trim(reg).empty()) continue;
    auto loops = split(reg, '&');
    TopoDS_Shape solid = makeLoopPrism(loops[0], h);
    for (size_t i = 1; i < loops.size(); ++i) {
      // holes go a little past both ends so the cut is clean
      gp_Trsf t;
      t.SetTranslation(gp_Vec(0, 0, -1));
      TopoDS_Shape hole = BRepBuilderAPI_Transform(makeLoopPrism(loops[i], h + 2), t, true).Shape();
      solid = BRepAlgoAPI_Cut(solid, hole).Shape();
    }
    out = has ? BRepAlgoAPI_Fuse(out, solid).Shape() : solid;
    has = true;
  }
  if (!has) throw UserError{"押し出す閉じた形 (プロファイル) がありません"};
  return unify(out);
}

bool isPrimitive(const std::string& t) {
  return t == "box" || t == "cylinder" || t == "sphere" || t == "cone" || t == "torus" ||
         t == "polygon" || t == "slot" || t == "tube" || t == "sketch" || t == "revolve" || t == "sweep" || t == "import";
}

TopoDS_Shape makePrimitive(const Feature& f) {
  const std::string& t = f.type;
  if (t == "box") {
    double w = f.n("w"), d = f.n("d"), h = f.n("h");
    requirePositive(w, "幅");
    requirePositive(d, "奥行");
    requirePositive(h, "高さ");
    return BRepPrimAPI_MakeBox(gp_Pnt(-w / 2, -d / 2, 0), w, d, h).Shape();
  }
  if (t == "cylinder") {
    double dia = f.n("dia"), h = f.n("h");
    requirePositive(dia, "直径");
    requirePositive(h, "高さ");
    return BRepPrimAPI_MakeCylinder(dia / 2, h).Shape();
  }
  if (t == "tube") {
    double od = f.n("od"), id = f.n("id"), h = f.n("h");
    requirePositive(od, "外径");
    requirePositive(h, "高さ");
    if (!(id >= 0 && id < od)) throw UserError{"内径は 0 以上・外径未満にしてください"};
    TopoDS_Shape outer = BRepPrimAPI_MakeCylinder(od / 2, h).Shape();
    if (id <= 0) return outer;
    TopoDS_Shape inner =
        BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0, 0, -1), gp::DZ()), id / 2, h + 2).Shape();
    return BRepAlgoAPI_Cut(outer, inner).Shape();
  }
  if (t == "sphere") {
    double dia = f.n("dia");
    requirePositive(dia, "直径");
    return BRepPrimAPI_MakeSphere(gp_Pnt(0, 0, 0), dia / 2).Shape();
  }
  if (t == "cone") {
    double d1 = f.n("d1"), d2 = f.n("d2"), h = f.n("h");
    requirePositive(h, "高さ");
    if (d1 < 0 || d2 < 0 || (d1 <= 0 && d2 <= 0))
      throw UserError{"下径・上径のどちらかは 0 より大きくしてください"};
    if (std::fabs(d1 - d2) < 1e-9) return BRepPrimAPI_MakeCylinder(d1 / 2, h).Shape();
    return BRepPrimAPI_MakeCone(d1 / 2, d2 / 2, h).Shape();
  }
  if (t == "torus") {
    double D = f.n("dmaj"), d = f.n("dmin");
    requirePositive(D, "中心径");
    requirePositive(d, "太さ");
    if (d >= D) throw UserError{"太さは中心径より小さくしてください"};
    return BRepPrimAPI_MakeTorus(D / 2, d / 2).Shape();
  }
  if (t == "polygon") {
    double dia = f.n("dia"), h = f.n("h");
    requirePositive(dia, "外接円の直径");
    requirePositive(h, "高さ");
    return makePolygonPrism((int)std::lround(f.n("sides", 6)), dia, h);
  }
  if (t == "slot") {
    double l = f.n("l"), w = f.n("w"), h = f.n("h");
    requirePositive(l, "長さ");
    requirePositive(w, "幅");
    requirePositive(h, "高さ");
    return makeSlot(l, w, h);
  }
  if (t == "sketch") {
    double h = f.n("h");
    requirePositive(h, "高さ");
    if (!f.s("prof").empty() || f.str.count("prof")) return makeProfilePrism(f.s("prof"), h);
    return makeSketchPrism(f.s("pts"), h);
  }
  if (t == "import") {
    // a STEP / STL file: centred on the Z axis, standing on the XY plane, scaled by "scale" (%)
    std::string err;
    TopoDS_Shape s = loadImport(f.s("file"), err);
    if (s.IsNull()) throw UserError{err.empty() ? "ファイルを読み込めませんでした" : err};
    Bnd_Box b = bounds(s);
    if (b.IsVoid()) throw UserError{"読み込んだ形状が空です"};
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    double k = f.n("scale", 100) / 100.0;
    if (!(k > 1e-4 && k < 1e4)) throw UserError{"倍率は 0 より大きくしてください"};
    gp_Trsf mv, sc;
    mv.SetTranslation(gp_Vec(-(x0 + x1) / 2, -(y0 + y1) / 2, -z0));
    if (std::fabs(k - 1) < 1e-12) return s.Moved(TopLoc_Location(mv));  // no copy of a large mesh
    sc.SetScale(gp_Pnt(0, 0, 0), k);
    return BRepBuilderAPI_Transform(s, sc * mv, true).Shape();
  }
  if (t == "sweep") return makeSweep(f);
  if (t == "revolve") {
    double deg = f.n("ang", 360);
    if (!(deg > 0 && deg <= 360)) throw UserError{"回転の角度は 0 より大きく 360 以下にしてください"};
    // 反転: the other way round the axis
    return makeProfileRevol(f.s("prof"), f.s("axis"), f.s("flip") == "rev" ? -deg : deg);
  }
  throw UserError{"不明な形状: " + t};
}

gp_Trsf placement(const Feature& f) {
  gp_Trsf rx, ry, rz, tr;
  rx.SetRotation(gp::OX(), f.n("rx") * kPi / 180.0);
  ry.SetRotation(gp::OY(), f.n("ry") * kPi / 180.0);
  rz.SetRotation(gp::OZ(), f.n("rz") * kPi / 180.0);
  tr.SetTranslation(gp_Vec(f.n("x"), f.n("y"), f.n("z")));
  return tr * rz * ry * rx;
}

TopoDS_Shape transformed(const TopoDS_Shape& s, const gp_Trsf& t) {
  return BRepBuilderAPI_Transform(s, t, true).Shape();
}

// pattern offsets (in the plane given by unit vectors ua, ub)
std::vector<gp_Vec> patternOffsets(const Feature& f, const gp_Vec& ua, const gp_Vec& ub) {
  int na = std::max(1, (int)std::lround(f.n("na", 1)));
  int nb = std::max(1, (int)std::lround(f.n("nb", 1)));
  if (na * nb > 400) throw UserError{"パターンの数が多すぎます (最大 400)"};
  double pa = f.n("pa"), pb = f.n("pb");
  std::vector<gp_Vec> out;
  for (int i = 0; i < na; ++i)
    for (int j = 0; j < nb; ++j) out.push_back(ua * (pa * i) + ub * (pb * j));
  return out;
}

TopoDS_Shape combine(const TopoDS_Shape& base, bool hasBase, const TopoDS_Shape& tool,
                     const std::string& op, OwnerMap* own = nullptr, int mine = -1) {
  if (!hasBase) {
    if (op == "sub" || op == "int")
      throw UserError{"最初の形状は「追加」にしてください"};
    claim(own, tool, mine);
    return tool;
  }
  TopoDS_Shape r;
  if (op == "sub") {
    BRepAlgoAPI_Cut c(base, tool);
    if (!c.IsDone()) throw UserError{"削除(差)の計算に失敗しました"};
    r = c.Shape();
    carry(own, c, r, mine);
  } else if (op == "int") {
    BRepAlgoAPI_Common c(base, tool);
    if (!c.IsDone()) throw UserError{"共通部分の計算に失敗しました"};
    r = c.Shape();
    carry(own, c, r, mine);
  } else {
    BRepAlgoAPI_Fuse c(base, tool);
    if (!c.IsDone()) throw UserError{"追加(和)の計算に失敗しました"};
    r = c.Shape();
    carry(own, c, r, mine);
  }
  return r;
}

// 1.39 終端 of a 押し出し ("sketch"): 全貫通 (end=all, cuts) and 面まで (end=face, with upto = "ox,oy,oz,nx,ny,nz", world).
// The prism is made long enough to go through the whole part (from its face, the way it goes: edir up / down / sym);
// for 面まで, whatever lies beyond the face's plane (seen from the sketch) is then cut off it.
bool endsElsewhere(const Feature& f) {
  if (f.type != "sketch") return false;
  std::string end = f.s("end", "dist");
  return (end == "all" && f.s("op") == "sub") || (end == "face" && !f.s("upto").empty());
}

TopoDS_Shape makeEndedPrism(const Feature& f, const TopoDS_Shape& cur, bool has) {
  double h = f.n("h");
  std::string dir = f.s("edir", "up");
  // long enough: twice the part's size, from wherever the sketch is
  double L = 100;
  gp_Trsf pl = placement(f);
  gp_Pnt o0 = gp_Pnt(0, 0, 0).Transformed(pl);
  if (has) {
    Bnd_Box b = bounds(cur);
    if (!b.IsVoid()) {
      double x0, y0, z0, x1, y1, z1;
      b.Get(x0, y0, z0, x1, y1, z1);
      for (int k = 0; k < 8; ++k) {
        gp_Pnt c((k & 1) ? x1 : x0, (k & 2) ? y1 : y0, (k & 4) ? z1 : z0);
        L = std::max(L, 2 * c.Distance(o0) + 10);
      }
    }
  }
  if (f.s("end") == "face") {
    std::vector<double> u;
    for (const std::string& t : split(f.s("upto"), ',')) { double d; if (parseNumber(trim(t), d)) u.push_back(d); }
    if (u.size() == 6) {
      gp_Pnt O(u[0], u[1], u[2]);
      L = std::max(L, 2 * O.Distance(o0) + 10);
    }
  }
  Feature g = f;
  g.num["h"] = dir == "sym" ? 2 * L : L;
  TopoDS_Shape made = makePrimitive(g);
  // the face end stays where the feature's height put it
  double z0 = dir == "down" ? h - L : dir == "sym" ? h / 2 - L : 0;
  gp_Trsf sh;
  sh.SetTranslation(gp_Vec(0, 0, z0));
  TopoDS_Shape tool = transformed(transformed(made, sh), pl);
  if (f.s("end") == "face") {
    std::vector<double> u;
    for (const std::string& t : split(f.s("upto"), ',')) { double d; if (parseNumber(trim(t), d)) u.push_back(d); }
    if (u.size() != 6) throw UserError{"止める面を選んでください"};
    gp_Pnt O(u[0], u[1], u[2]);
    gp_Vec n(u[3], u[4], u[5]);
    if (n.Magnitude() < 1e-9) throw UserError{"止める面を選び直してください"};
    n.Normalize();
    // the sketch's face (where the prism starts)
    gp_Pnt s = gp_Pnt(0, 0, dir == "down" ? h : dir == "sym" ? h / 2 : 0).Transformed(pl);
    double d = gp_Vec(O, s).Dot(n);
    // (the cut reaches 0.01 mm out of its face: within 0.05 mm it is the sketch's own face)
    if (std::fabs(d) < 0.05) throw UserError{"スケッチと同じ面です。別の面を選んでください"};
    // beyond the plane, away from the sketch: a large box on that side
    gp_Dir far(d > 0 ? -n : n);
    gp_Dir x = std::fabs(far.Z()) < 0.9 ? gp_Dir(gp_Vec(far.XYZ()).Crossed(gp_Vec(0, 0, 1))) : gp_Dir(gp_Vec(far.XYZ()).Crossed(gp_Vec(1, 0, 0)));
    gp_Dir y = far.Crossed(x);
    double B = 4 * L;
    gp_Pnt corner = O.Translated(gp_Vec(x) * -B).Translated(gp_Vec(y) * -B);
    TopoDS_Shape box = BRepPrimAPI_MakeBox(gp_Ax2(corner, far, x), 2 * B, 2 * B, B).Shape();
    BRepAlgoAPI_Cut c(tool, box);
    if (!c.IsDone()) throw UserError{"面までの形を作れませんでした"};
    tool = c.Shape();
    if (countSolids(tool) == 0) throw UserError{"選んだ面までの間に形がありません。押し出しの向きか面を確かめてください"};
  }
  return tool;
}

TopoDS_Shape compoundOf(const std::vector<TopoDS_Shape>& shapes) {
  if (shapes.size() == 1) return shapes[0];
  // fuse all copies together so the boolean sees one tool
  TopoDS_Shape acc = shapes[0];
  for (size_t i = 1; i < shapes.size(); ++i) acc = BRepAlgoAPI_Fuse(acc, shapes[i]).Shape();
  return acc;
}

// ---- holes ----
TopoDS_Shape makeHoleTool(const Feature& f, const TopoDS_Shape& base) {
  double dia = f.n("dia");
  requirePositive(dia, "穴径");
  double depth = f.n("depth");  // 0 = through
  double cbd = f.n("cbd"), cbh = f.n("cbh");
  std::string axis = f.s("axis", "z");
  Bnd_Box b = bounds(base);
  double xmin, ymin, zmin, xmax, ymax, zmax;
  b.Get(xmin, ymin, zmin, xmax, ymax, zmax);

  // drilling direction = -axis, starting at max side
  gp_Vec dir, ua, ub;
  double start, span;
  double a = f.n("a"), bb = f.n("b");
  gp_Pnt origin;
  if (axis == "x") {
    dir = gp_Vec(-1, 0, 0); ua = gp_Vec(0, 1, 0); ub = gp_Vec(0, 0, 1);
    start = xmax; span = xmax - xmin;
    origin = gp_Pnt(start, a, bb);
  } else if (axis == "y") {
    dir = gp_Vec(0, -1, 0); ua = gp_Vec(1, 0, 0); ub = gp_Vec(0, 0, 1);
    start = ymax; span = ymax - ymin;
    origin = gp_Pnt(a, start, bb);
  } else {
    dir = gp_Vec(0, 0, -1); ua = gp_Vec(1, 0, 0); ub = gp_Vec(0, 1, 0);
    start = zmax; span = zmax - zmin;
    origin = gp_Pnt(a, bb, start);
  }
  double len = depth > 0 ? depth : span + 2.0;
  if (depth < 0) throw UserError{"深さは 0 (貫通) 以上にしてください"};
  const double over = 1.0;  // start a bit outside the part
  gp_Dir d(dir);
  gp_Pnt p0 = origin.Translated(-gp_Vec(d) * over);
  TopoDS_Shape tool = BRepPrimAPI_MakeCylinder(gp_Ax2(p0, d), dia / 2, len + over).Shape();
  if (cbd > 0 && cbh > 0) {
    if (cbd <= dia) throw UserError{"座ぐり径は穴径より大きくしてください"};
    TopoDS_Shape cb = BRepPrimAPI_MakeCylinder(gp_Ax2(p0, d), cbd / 2, cbh + over).Shape();
    tool = BRepAlgoAPI_Fuse(tool, cb).Shape();
  }
  std::vector<TopoDS_Shape> copies;
  for (const gp_Vec& off : patternOffsets(f, ua, ub)) {
    gp_Trsf t;
    t.SetTranslation(off);
    copies.push_back(transformed(tool, t));
  }
  return compoundOf(copies);
}

// ---- edge / face selection ----
bool edgeMatches(const TopoDS_Edge& e, const std::string& sel, const double bb[6], double tol) {
  if (BRep_Tool::Degenerated(e)) return false;
  if (sel == "all") return true;
  Bnd_Box b;
  BRepBndLib::Add(e, b);
  double x0, y0, z0, x1, y1, z1;
  b.Get(x0, y0, z0, x1, y1, z1);
  BRepAdaptor_Curve c(e);
  if (sel == "vertical") {
    if (c.GetType() != GeomAbs_Line) return false;
    gp_Dir d = c.Line().Direction();
    return std::fabs(d.Z()) > 0.9999;
  }
  if (sel == "top") return std::fabs(z0 - bb[5]) < tol && std::fabs(z1 - bb[5]) < tol;
  if (sel == "bottom") return std::fabs(z0 - bb[2]) < tol && std::fabs(z1 - bb[2]) < tol;
  if (sel == "topbottom")
    return (std::fabs(z0 - bb[5]) < tol && std::fabs(z1 - bb[5]) < tol) ||
           (std::fabs(z0 - bb[2]) < tol && std::fabs(z1 - bb[2]) < tol);
  if (sel == "circle") return c.GetType() == GeomAbs_Circle;
  return false;
}

std::vector<TopoDS_Edge> selectEdges(const TopoDS_Shape& s, const std::string& sel) {
  Bnd_Box b = bounds(s);
  double bb[6];
  b.Get(bb[0], bb[1], bb[2], bb[3], bb[4], bb[5]);
  double diag = std::sqrt((bb[3] - bb[0]) * (bb[3] - bb[0]) + (bb[4] - bb[1]) * (bb[4] - bb[1]) +
                          (bb[5] - bb[2]) * (bb[5] - bb[2]));
  double tol = std::max(1e-4, diag * 1e-6);
  EdgeFaceMap e2f;
  TopExp::MapShapesAndAncestors(s, TopAbs_EDGE, TopAbs_FACE, e2f);
  std::vector<TopoDS_Edge> out;
  for (int i = 1; i <= e2f.Extent(); ++i) {
    TopoDS_Edge e = TopoDS::Edge(e2f.FindKey(i));
    // skip seam edges (e.g. the vertical seam line of a cylindrical hole)
    bool seam = false;
    for (ShapeList::Iterator it(e2f.FindFromIndex(i)); it.More(); it.Next())
      if (BRep_Tool::IsClosed(e, TopoDS::Face(it.Value()))) seam = true;
    if (seam) continue;
    if (edgeMatches(e, sel, bb, tol)) out.push_back(e);
  }
  return out;
}

std::vector<TopoDS_Face> selectOpenFaces(const TopoDS_Shape& s, const std::string& which) {
  Bnd_Box b = bounds(s);
  double bb[6];
  b.Get(bb[0], bb[1], bb[2], bb[3], bb[4], bb[5]);
  std::vector<TopoDS_Face> out;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
    TopoDS_Face face = TopoDS::Face(ex.Current());
    BRepAdaptor_Surface surf(face);
    if (surf.GetType() != GeomAbs_Plane) continue;
    gp_Pln pl = surf.Plane();
    gp_Dir n = pl.Axis().Direction();
    if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
    double z = pl.Location().Z();
    if (which == "top" && n.Z() > 0.9999 && std::fabs(z - bb[5]) < 1e-4) out.push_back(face);
    if (which == "bottom" && n.Z() < -0.9999 && std::fabs(z - bb[2]) < 1e-4) out.push_back(face);
  }
  return out;
}

std::string selLabel(const std::string& sel) {
  if (sel == "all") return "すべての辺";
  if (sel == "vertical") return "縦の辺";
  if (sel == "top") return "上面の辺";
  if (sel == "bottom") return "底面の辺";
  if (sel == "topbottom") return "上面と底面の辺";
  if (sel == "circle") return "円形の辺";
  return sel;
}

// the edges that can be picked (no seams, not degenerated), in a fixed order, with points along each
struct PickEdge { TopoDS_Edge edge; std::vector<gp_Pnt> pts; gp_Pnt mid; };

std::vector<PickEdge> pickEdges(const TopoDS_Shape& s) {
  std::vector<PickEdge> out;
  EdgeFaceMap e2f;
  TopExp::MapShapesAndAncestors(s, TopAbs_EDGE, TopAbs_FACE, e2f);
  for (int i = 1; i <= e2f.Extent(); ++i) {
    TopoDS_Edge e = TopoDS::Edge(e2f.FindKey(i));
    if (BRep_Tool::Degenerated(e)) continue;
    const ShapeList& fl = e2f.FindFromIndex(i);
    if (fl.IsEmpty()) continue;
    if (BRep_Tool::IsClosed(e, TopoDS::Face(fl.First()))) continue;  // seam
    BRepAdaptor_Curve c(e);
    double a = c.FirstParameter(), b = c.LastParameter();
    int n = c.GetType() == GeomAbs_Line ? 2 : 33;
    PickEdge pe;
    pe.edge = e;
    for (int k = 0; k < n; ++k) pe.pts.push_back(c.Value(a + (b - a) * k / (n - 1)));
    pe.mid = c.Value((a + b) / 2);
    out.push_back(pe);
  }
  return out;
}

double distToEdge(const PickEdge& pe, const gp_Pnt& p) {
  double best = 1e300;
  for (size_t k = 0; k + 1 < pe.pts.size(); ++k) {
    gp_Vec ab(pe.pts[k], pe.pts[k + 1]), ap(pe.pts[k], p);
    double l2 = ab.SquareMagnitude();
    double t = l2 > 1e-18 ? std::max(0.0, std::min(1.0, ap.Dot(ab) / l2)) : 0.0;
    gp_Pnt q = pe.pts[k].Translated(ab * t);
    best = std::min(best, q.Distance(p));
  }
  return best;
}

TopoDS_Shape applyFillet(const TopoDS_Shape& s, const Feature& f, bool chamfer, OwnerMap* own = nullptr, int mine = -1) {
  double r = f.n("r");
  requirePositive(r, chamfer ? "面取り量" : "半径");
  std::vector<TopoDS_Edge> edges;
  if (f.str.count("edges")) {
    // edges picked in the 3D view, each kept as a point on it: the nearest edge to each point
    std::string pts = f.s("edges");
    if (trim(pts).empty()) return s;  // none picked yet
    auto cand = pickEdges(s);
    Bnd_Box b = bounds(s);
    double bb[6];
    b.Get(bb[0], bb[1], bb[2], bb[3], bb[4], bb[5]);
    double diag = std::sqrt((bb[3] - bb[0]) * (bb[3] - bb[0]) + (bb[4] - bb[1]) * (bb[4] - bb[1]) + (bb[5] - bb[2]) * (bb[5] - bb[2]));
    double tol = std::max(0.5, diag * 0.02);
    std::vector<bool> used(cand.size(), false);
    for (const std::string& q : split(pts, ';')) {
      auto t = split(q, ',');
      double v[3];
      if (t.size() != 3) continue;
      bool ok = true;
      for (int i = 0; i < 3; ++i) ok = ok && parseNumber(trim(t[i]), v[i]);
      if (!ok) continue;
      gp_Pnt p(v[0], v[1], v[2]);
      int best = -1;
      double bd = tol;
      for (size_t i = 0; i < cand.size(); ++i) {
        double d = distToEdge(cand[i], p);
        if (d < bd) { bd = d; best = (int)i; }
      }
      if (best >= 0 && !used[best]) { used[best] = true; edges.push_back(cand[best].edge); }
    }
    if (edges.empty()) throw UserError{"選んだ辺が見つかりません (形が変わった可能性があります)。辺を選び直してください"};
  } else {
    std::string sel = f.s("sel", "vertical");
    edges = selectEdges(s, sel);
    if (edges.empty()) throw UserError{"対象の辺 (" + selLabel(sel) + ") が見つかりません"};
  }
  TopoDS_Shape out;
  if (chamfer) {
    BRepFilletAPI_MakeChamfer mk(s);
    // 45° (the same on both faces), or the distance on one face and the angle from it
    double ang = f.n("ang", 45);
    if (!(ang > 0 && ang < 90)) throw UserError{"面取りの角度は 0 より大きく 90 より小さくしてください"};
    bool other = f.s("side", "a") == "b";
    EdgeFaceMap e2f;
    if (std::fabs(ang - 45) > 1e-9) TopExp::MapShapesAndAncestors(s, TopAbs_EDGE, TopAbs_FACE, e2f);
    for (auto& e : edges) {
      if (std::fabs(ang - 45) <= 1e-9 || !e2f.Contains(e)) { mk.Add(r, e); continue; }
      const ShapeList& fl = e2f.FindFromKey(e);
      TopoDS_Face face = TopoDS::Face(other && fl.Extent() > 1 ? fl.Last() : fl.First());
      mk.AddDA(r, ang * kPi / 180.0, e, face);
    }
    try {
      mk.Build();
    } catch (const Standard_Failure&) {
      throw UserError{"この辺には面取りできません (曲面になめらかにつながる辺など)。別の辺を選んでください"};
    }
    if (!mk.IsDone()) throw UserError{"面取りに失敗しました (量が大きすぎる可能性があります)"};
    out = mk.Shape();
    carry(own, mk, out, mine);
  } else {
    BRepFilletAPI_MakeFillet mk(s);
    for (auto& e : edges) mk.Add(r, e);
    try {
      mk.Build();
    } catch (const Standard_Failure&) {
      throw UserError{"この辺は丸められません (曲面になめらかにつながる辺など)。別の辺を選んでください"};
    }
    if (!mk.IsDone()) throw UserError{"フィレットに失敗しました (半径が大きすぎる可能性があります)"};
    out = mk.Shape();
    carry(own, mk, out, mine);
  }
  return out;
}

// the flat faces of a shape in a fixed order (references number them this way)
std::vector<TopoDS_Face> listedFaces(const TopoDS_Shape& s) {
  std::vector<TopoDS_Face> out;
  NCollection_IndexedMap<TopoDS_Shape, TopTools_ShapeMapHasher> seen;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
    TopoDS_Face face = TopoDS::Face(ex.Current());
    if (seen.Contains(face)) continue;
    seen.Add(face);
    BRepAdaptor_Surface surf(face);
    if (surf.GetType() != GeomAbs_Plane) continue;
    GProp_GProps props;
    BRepGProp::SurfaceProperties(face, props);
    if (props.Mass() < 1e-6) continue;
    out.push_back(face);
  }
  return out;
}

gp_Dir outNormal(const TopoDS_Face& face) {
  BRepAdaptor_Surface surf(face);
  gp_Dir n = surf.Plane().Axis().Direction();
  if (face.Orientation() == TopAbs_REVERSED) n.Reverse();
  return n;
}

gp_Pnt centreOf(const TopoDS_Face& face) {
  GProp_GProps props;
  BRepGProp::SurfaceProperties(face, props);
  return props.CentreOfMass();
}

// faces of the part [s] that lie in face [ref] (of a feature's own shape): same plane, same side, inside it
std::vector<TopoDS_Face> facesIn(const TopoDS_Shape& s, const TopoDS_Face& ref) {
  std::vector<TopoDS_Face> out;
  gp_Dir rn = outNormal(ref);
  gp_Pln rp = BRepAdaptor_Surface(ref).Plane();
  for (const TopoDS_Face& face : listedFaces(s)) {
    if (outNormal(face).Dot(rn) < 0.9999) continue;
    gp_Pnt c = centreOf(face);
    if (rp.Distance(c) > 1e-4) continue;
    BRepClass_FaceClassifier fc(ref, c, 1e-4);
    if (fc.State() == TopAbs_IN || fc.State() == TopAbs_ON) out.push_back(face);
  }
  return out;
}

TopoDS_Shape applyShell(const TopoDS_Shape& s, const Feature& f, const std::vector<TopoDS_Shape>& tools, size_t self, OwnerMap* own = nullptr) {
  int mine = (int)self;
  double t = f.n("t");
  requirePositive(t, "肉厚");
  if (f.str.count("faces")) {
    // faces picked in the 3D view, each as "face k of feature j": found again on the part as it is now
    std::string v = f.s("faces");
    if (!v.empty() && v[0] == '@') v = v.substr(1);
    ShapeList list;
    int n = 0;
    for (const std::string& q : split(v, ';')) {
      auto jk = split(trim(q), ':');
      double dj, dk;
      if (jk.size() != 2 || !parseNumber(jk[0], dj) || !parseNumber(jk[1], dk)) continue;
      int j = (int)std::lround(dj), k = (int)std::lround(dk);
      ++n;
      if (j < 0 || (size_t)j >= self || tools[j].IsNull()) throw UserError{"開口にする面が見つかりません (元の形状が削除されたか、後ろに移動されています)"};
      auto fl = listedFaces(tools[j]);
      if (k < 0 || k >= (int)fl.size()) throw UserError{"開口にする面が見つかりません。面を選び直してください"};
      auto found = facesIn(s, fl[k]);
      if (found.empty()) throw UserError{"開口にする面が見つかりません (形が変わった可能性があります)。面を選び直してください"};
      for (auto& fc : found) list.Append(fc);
    }
    if (n == 0) return s;  // none picked yet
    BRepOffsetAPI_MakeThickSolid mk;
    mk.MakeThickSolidByJoin(s, list, -t, 1e-3);
    mk.Build();
    if (!mk.IsDone()) throw UserError{"シェル化に失敗しました (肉厚が大きすぎる可能性があります)"};
    carry(own, mk, mk.Shape(), mine);
    return mk.Shape();
  }
  std::string open = f.s("open", "top");
  auto faces = selectOpenFaces(s, open);
  if (faces.empty())
    throw UserError{std::string("開口にする平らな") + (open == "bottom" ? "底面" : "上面") +
                    "が見つかりません"};
  ShapeList list;
  for (auto& fc : faces) list.Append(fc);
  BRepOffsetAPI_MakeThickSolid mk;
  mk.MakeThickSolidByJoin(s, list, -t, 1e-3);
  mk.Build();
  if (!mk.IsDone()) throw UserError{"シェル化に失敗しました (肉厚が大きすぎる可能性があります)"};
  carry(own, mk, mk.Shape(), mine);
  return mk.Shape();
}

// ---- パターン: copies of earlier features ----
// the moves of the copies (the original itself not included)
std::vector<gp_Trsf> patternMoves(const Feature& f) {
  std::vector<gp_Trsf> out;
  if (f.s("kind", "lin") == "circ") {
    int n = std::max(1, (int)std::lround(f.n("n", 1)));
    if (n > 400) throw UserError{"パターンの数が多すぎます (最大 400)"};
    double ang = f.n("ang", 360);
    if (!(ang > 0 && ang <= 360 + 1e-9)) throw UserError{"パターンの角度は 0 より大きく 360 以下にしてください"};
    gp_Vec a(f.n("ax"), f.n("ay"), f.n("az", 1));
    if (a.Magnitude() < 1e-12) throw UserError{"パターンの軸がありません"};
    gp_Ax1 axis(gp_Pnt(f.n("cx"), f.n("cy"), f.n("cz")), gp_Dir(a));
    // a full turn shares it out evenly; less than that goes from the first copy to the last
    double step = (std::fabs(ang - 360) < 1e-9 || n == 1) ? 360.0 / n : ang / (n - 1);
    for (int k = 1; k < n; ++k) {
      gp_Trsf t;
      t.SetRotation(axis, step * k * kPi / 180.0);
      out.push_back(t);
    }
    return out;
  }
  int n1 = std::max(1, (int)std::lround(f.n("n1", 1)));
  int n2 = std::max(1, (int)std::lround(f.n("n2", 1)));
  if (n1 * n2 > 400) throw UserError{"パターンの数が多すぎます (最大 400)"};
  gp_Vec u(f.n("ux", 1), f.n("uy"), f.n("uz")), v(f.n("vx"), f.n("vy", 1), f.n("vz"));
  for (int i = 0; i < n1; ++i)
    for (int j = 0; j < n2; ++j) {
      if (i == 0 && j == 0) continue;
      gp_Trsf t;
      t.SetTranslation(u * (f.n("d1") * i) + v * (f.n("d2") * j));
      out.push_back(t);
    }
  return out;
}

void checkResult(const TopoDS_Shape& s) {
  if (s.IsNull() || countSolids(s) == 0) throw UserError{"形状が空になりました"};
}

}  // namespace

BuildResult build(const std::string& spec) {
  BuildResult res;
  std::vector<Feature> feats;
  try {
    feats = parseSpec(spec);
  } catch (...) {
    res.error = "データの読み込みに失敗しました";
    return res;
  }
  TopoDS_Shape cur;
  bool has = false;
  OwnerMap owners;
  // what each shape / hole added or cut (for パターン), and how
  std::vector<TopoDS_Shape> tools(feats.size());
  std::vector<std::string> ops(feats.size());
  // each feature's own shape, for references (a shape without its repeats)
  res.tools.assign(feats.size(), TopoDS_Shape());
  for (size_t i = 0; i < feats.size(); ++i) {
    const Feature& f = feats[i];
    if (f.n("enabled", 1) == 0) continue;
    try {
      if (isPrimitive(f.type)) {
        TopoDS_Shape base;
        if (endsElsewhere(f)) base = makeEndedPrism(f, cur, has);
        else {
          TopoDS_Shape made = makePrimitive(f);
          base = f.type == "import" ? made.Moved(TopLoc_Location(placement(f))) : transformed(made, placement(f));
        }
        res.tools[i] = base;
        std::vector<TopoDS_Shape> copies;
        for (const gp_Vec& off : patternOffsets(f, gp_Vec(1, 0, 0), gp_Vec(0, 1, 0))) {
          gp_Trsf t;
          t.SetTranslation(off);
          copies.push_back(f.type == "import" ? base.Moved(TopLoc_Location(t)) : transformed(base, t));
        }
        TopoDS_Shape tool = compoundOf(copies);
        cur = combine(cur, has, tool, f.s("op", "add"), &owners, (int)i);
        tools[i] = tool;
        ops[i] = f.s("op", "add");
        has = true;
      } else if (f.type == "hole") {
        if (!has) throw UserError{"穴の前に形状を追加してください"};
        TopoDS_Shape ht = makeHoleTool(f, cur);
        cur = combine(cur, has, ht, "sub", &owners, (int)i);
        tools[i] = ht;
        res.tools[i] = ht;
        ops[i] = "sub";
      } else if (f.type == "pattern") {
        if (!has) throw UserError{"パターンの前に形状を追加してください"};
        std::string src = f.s("src");
        if (!src.empty() && src[0] == '@') src = src.substr(1);
        std::vector<int> idx;
        for (const std::string& t : split(src, ',')) {
          double d;
          if (parseNumber(trim(t), d)) idx.push_back((int)std::lround(d));
        }
        if (idx.empty()) throw UserError{"パターンにする形状を選んでください"};
        auto moves = patternMoves(f);
        std::vector<TopoDS_Shape> mine;
        for (int j : idx) {
          if (j < 0 || j >= (int)i) throw UserError{"パターンの対象は、パターンより前の形状にしてください"};
          if (feats[j].n("enabled", 1) == 0) continue;  // hidden: no copies either
          if (tools[j].IsNull()) throw UserError{"パターンにできるのは形状・押し出し・回転・穴です"};
          if (ops[j] == "int") throw UserError{"「交差」の形状はパターンにできません"};
          if (moves.empty()) continue;
          std::vector<TopoDS_Shape> copies;
          for (const gp_Trsf& t : moves) copies.push_back(transformed(tools[j], t));
          TopoDS_Shape c = compoundOf(copies);
          cur = combine(cur, has, c, ops[j], &owners, (int)i);
          mine.push_back(c);
        }
        if (!mine.empty()) res.tools[i] = compoundOf(mine);
      } else if (f.type == "fillet" || f.type == "chamfer") {
        if (!has) throw UserError{"フィレット/面取りの前に形状を追加してください"};
        cur = applyFillet(cur, f, f.type == "chamfer", &owners, (int)i);
      } else if (f.type == "shell") {
        if (!has) throw UserError{"シェルの前に形状を追加してください"};
        cur = applyShell(cur, f, res.tools, i, &owners);
      } else {
        throw UserError{"不明な機能: " + f.type};
      }
      cur = unify(cur, &owners);
      checkResult(cur);
    } catch (const UserError& e) {
      res.error = e.msg;
      res.errorFeature = (int)i;
      return res;
    } catch (const Standard_Failure& e) {
      res.error = std::string("計算エラー: ") + e.what();
      res.errorFeature = (int)i;
      return res;
    } catch (...) {
      res.error = "計算エラー";
      res.errorFeature = (int)i;
      return res;
    }
  }
  if (!has) {
    res.error = "形状がありません";
    return res;
  }
  res.ok = true;
  res.shape = cur;
  for (TopExp_Explorer ex(cur, TopAbs_FACE); ex.More(); ex.Next()) {
    const int* o = owners.Seek(ex.Current());
    res.faceOwner.push_back(o ? *o : -1);
  }
  return res;
}

ShapeInfo info(const TopoDS_Shape& s) {
  ShapeInfo inf;
  if (s.IsNull()) return inf;
  Bnd_Box b = bounds(s);
  if (!b.IsVoid()) b.Get(inf.bbox[0], inf.bbox[1], inf.bbox[2], inf.bbox[3], inf.bbox[4], inf.bbox[5]);
  GProp_GProps vp, sp;
  BRepGProp::VolumeProperties(s, vp);
  BRepGProp::SurfaceProperties(s, sp);
  inf.volume = vp.Mass();
  inf.area = sp.Mass();
  inf.solids = countSolids(s);
  for (TopExp_Explorer e(s, TopAbs_FACE); e.More(); e.Next()) ++inf.faces;
  BRepCheck_Analyzer an(s);
  inf.valid = an.IsValid();
  return inf;
}

MeshData mesh(const TopoDS_Shape& s, double lin, double ang, const std::vector<int>* faceOwner) {
  MeshData md;
  if (s.IsNull()) return md;
  BRepMesh_IncrementalMesh mesher(s, lin, false, ang, true);
  int fi = -1;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
    ++fi;
    TopoDS_Face face = TopoDS::Face(ex.Current());
    TopLoc_Location loc;
    Handle(Poly_Triangulation) tri = BRep_Tool::Triangulation(face, loc);
    if (tri.IsNull()) continue;
    if (faceOwner) {
      float o = fi < (int)faceOwner->size() ? (float)(*faceOwner)[fi] : -1.f;
      md.owners.insert(md.owners.end(), tri->NbTriangles(), o);
    }
    if (!tri->HasNormals()) BRepLib_ToolTriangulatedShape::ComputeNormals(face, tri);
    const gp_Trsf& tr = loc.Transformation();
    bool rev = face.Orientation() == TopAbs_REVERSED;
    for (int t = 1; t <= tri->NbTriangles(); ++t) {
      int n1, n2, n3;
      tri->Triangle(t).Get(n1, n2, n3);
      if (rev) std::swap(n2, n3);
      int ids[3] = {n1, n2, n3};
      gp_Pnt p[3];
      for (int k = 0; k < 3; ++k) p[k] = tri->Node(ids[k]).Transformed(tr);
      gp_Vec fn = gp_Vec(p[0], p[1]).Crossed(gp_Vec(p[0], p[2]));
      for (int k = 0; k < 3; ++k) {
        gp_Dir nd;
        bool okN = false;
        if (tri->HasNormals()) {
          gp_Dir d = tri->Normal(ids[k]);
          d.Transform(tr);
          if (rev) d.Reverse();
          nd = d;
          okN = true;
        }
        if (!okN) {
          if (fn.Magnitude() > 1e-12) nd = gp_Dir(fn);
          else nd = gp::DZ();
        }
        md.tris.push_back((float)p[k].X());
        md.tris.push_back((float)p[k].Y());
        md.tris.push_back((float)p[k].Z());
        md.tris.push_back((float)nd.X());
        md.tris.push_back((float)nd.Y());
        md.tris.push_back((float)nd.Z());
      }
    }
  }
  // edges (skip seams and degenerated), each edge once
  EdgeFaceMap e2f;
  TopExp::MapShapesAndAncestors(s, TopAbs_EDGE, TopAbs_FACE, e2f);
  for (int i = 1; i <= e2f.Extent(); ++i) {
    TopoDS_Edge e = TopoDS::Edge(e2f.FindKey(i));
    if (BRep_Tool::Degenerated(e)) continue;
    const ShapeList& fl = e2f.FindFromIndex(i);
    if (fl.IsEmpty()) continue;
    TopoDS_Face face = TopoDS::Face(fl.First());
    if (BRep_Tool::IsClosed(e, face)) continue;  // seam line
    TopLoc_Location loc;
    Handle(Poly_Triangulation) tri = BRep_Tool::Triangulation(face, loc);
    if (tri.IsNull()) continue;
    Handle(Poly_PolygonOnTriangulation) poly = BRep_Tool::PolygonOnTriangulation(e, tri, loc);
    if (poly.IsNull()) continue;
    const gp_Trsf& tr = loc.Transformation();
    const NCollection_Array1<int>& nodes = poly->Nodes();
    for (int k = nodes.Lower(); k < nodes.Upper(); ++k) {
      gp_Pnt a = tri->Node(nodes(k)).Transformed(tr);
      gp_Pnt b = tri->Node(nodes(k + 1)).Transformed(tr);
      md.edges.push_back((float)a.X());
      md.edges.push_back((float)a.Y());
      md.edges.push_back((float)a.Z());
      md.edges.push_back((float)b.X());
      md.edges.push_back((float)b.Y());
      md.edges.push_back((float)b.Z());
    }
  }
  return md;
}

std::vector<float> edgeList(const TopoDS_Shape& s) {
  std::vector<float> out;
  for (const PickEdge& pe : pickEdges(s)) {
    out.push_back((float)pe.pts.size());
    out.push_back((float)pe.mid.X()); out.push_back((float)pe.mid.Y()); out.push_back((float)pe.mid.Z());
    for (const gp_Pnt& p : pe.pts) { out.push_back((float)p.X()); out.push_back((float)p.Y()); out.push_back((float)p.Z()); }
  }
  return out;
}

std::vector<float> faceListOf(const TopoDS_Shape& s, bool keepEmpty);

std::vector<float> faceList(const TopoDS_Shape& s) {
  return faceListOf(s, false);
}

std::vector<float> toolFaceList(const TopoDS_Shape& s) { return faceListOf(s, true); }

// [keepEmpty]: faces without loops are listed too, so the numbers match listedFaces
std::vector<float> faceListOf(const TopoDS_Shape& s, bool keepEmpty) {
  std::vector<float> out;
  for (const TopoDS_Face& face : listedFaces(s)) {
    gp_Dir n = outNormal(face);
    gp_Pnt c = centreOf(face);
    std::vector<std::vector<gp_Pnt>> loops;
    TopoDS_Wire outer = BRepTools::OuterWire(face);
    std::vector<TopoDS_Wire> wires;
    if (!outer.IsNull()) wires.push_back(outer);
    for (TopExp_Explorer w(face, TopAbs_WIRE); w.More(); w.Next())
      if (!outer.IsSame(w.Current())) wires.push_back(TopoDS::Wire(w.Current()));
    for (const TopoDS_Wire& w : wires) {
      std::vector<gp_Pnt> pts;
      for (BRepTools_WireExplorer we(w, face); we.More(); we.Next()) {
        const TopoDS_Edge& e = we.Current();
        if (BRep_Tool::Degenerated(e)) continue;
        BRepAdaptor_Curve cv(e);
        double a = cv.FirstParameter(), b = cv.LastParameter();
        int k = cv.GetType() == GeomAbs_Line ? 1 : 24;
        bool rev = e.Orientation() == TopAbs_REVERSED;
        for (int i = 0; i < k; ++i) {
          double t = (double)i / k;
          pts.push_back(cv.Value(rev ? b + (a - b) * t : a + (b - a) * t));
        }
      }
      if (pts.size() >= 3) loops.push_back(pts);
    }
    if (loops.empty() && !keepEmpty) continue;
    out.push_back((float)n.X()); out.push_back((float)n.Y()); out.push_back((float)n.Z());
    out.push_back((float)c.X()); out.push_back((float)c.Y()); out.push_back((float)c.Z());
    out.push_back((float)loops.size());
    for (const auto& l : loops) {
      out.push_back((float)l.size());
      for (const gp_Pnt& p : l) { out.push_back((float)p.X()); out.push_back((float)p.Y()); out.push_back((float)p.Z()); }
    }
  }
  return out;
}

std::string exportStep(const TopoDS_Shape& s, const std::string& path) {
  try {
    STEPControl_Writer w;
    Interface_Static::SetCVal("write.step.unit", "MM");
    Interface_Static::SetCVal("write.step.schema", "AP214IS");
    Interface_Static::SetCVal("write.step.product.name", "PocketCAD part");
    if (w.Transfer(s, STEPControl_AsIs) != IFSelect_RetDone) return "STEP 変換に失敗しました";
    if (w.Write(path.c_str()) != IFSelect_RetDone) return "STEP ファイルの書き込みに失敗しました";
    return "";
  } catch (const Standard_Failure& e) {
    return std::string("STEP 出力エラー: ") + e.what();
  } catch (...) {
    return "STEP 出力エラー";
  }
}

std::string exportStl(const TopoDS_Shape& s, const std::string& path) {
  try {
    Bnd_Box b = bounds(s);
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    double diag = std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
    double lin = std::min(0.02, std::max(0.002, diag * 2e-4));
    BRepMesh_IncrementalMesh mesher(s, lin, false, 0.15, true);

    // Collect triangles of all faces, welding coincident nodes (shared edges, sphere poles,
    // cone apex) into one vertex and dropping triangles that collapse, so the STL is closed.
    std::map<std::array<long long, 3>, uint32_t> index;
    std::vector<gp_Pnt> verts;
    std::vector<std::array<uint32_t, 3>> tris;
    const double q = 1e6;  // 1e-6 mm grid
    auto vid = [&](const gp_Pnt& p) {
      std::array<long long, 3> k = {std::llround(p.X() * q), std::llround(p.Y() * q),
                                    std::llround(p.Z() * q)};
      auto it = index.find(k);
      if (it != index.end()) return it->second;
      uint32_t id = (uint32_t)verts.size();
      index.emplace(k, id);
      verts.push_back(p);
      return id;
    };
    for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
      TopoDS_Face face = TopoDS::Face(ex.Current());
      TopLoc_Location loc;
      Handle(Poly_Triangulation) tri = BRep_Tool::Triangulation(face, loc);
      if (tri.IsNull()) return "STL 用のメッシュを作成できませんでした";
      const gp_Trsf& tr = loc.Transformation();
      bool rev = face.Orientation() == TopAbs_REVERSED;
      for (int t = 1; t <= tri->NbTriangles(); ++t) {
        int n1, n2, n3;
        tri->Triangle(t).Get(n1, n2, n3);
        if (rev) std::swap(n2, n3);
        uint32_t a = vid(tri->Node(n1).Transformed(tr));
        uint32_t b2 = vid(tri->Node(n2).Transformed(tr));
        uint32_t c = vid(tri->Node(n3).Transformed(tr));
        if (a == b2 || b2 == c || a == c) continue;  // collapsed triangle
        tris.push_back({a, b2, c});
      }
    }
    if (tris.empty()) return "STL のメッシュが空です";
    std::FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return "STL ファイルを作成できませんでした";
    char header[80] = {0};
    std::snprintf(header, sizeof(header), "PocketCAD binary STL (mm)");
    std::fwrite(header, 1, 80, f);
    uint32_t n = (uint32_t)tris.size();
    std::fwrite(&n, 4, 1, f);
    for (auto& t : tris) {
      const gp_Pnt &p0 = verts[t[0]], &p1 = verts[t[1]], &p2 = verts[t[2]];
      gp_Vec nv = gp_Vec(p0, p1).Crossed(gp_Vec(p0, p2));
      double len = nv.Magnitude();
      float rec[12] = {0};
      if (len > 1e-20) {
        rec[0] = (float)(nv.X() / len); rec[1] = (float)(nv.Y() / len); rec[2] = (float)(nv.Z() / len);
      }
      const gp_Pnt* ps[3] = {&p0, &p1, &p2};
      for (int k = 0; k < 3; ++k) {
        rec[3 + k * 3] = (float)ps[k]->X();
        rec[4 + k * 3] = (float)ps[k]->Y();
        rec[5 + k * 3] = (float)ps[k]->Z();
      }
      uint16_t attr = 0;
      std::fwrite(rec, 4, 12, f);
      std::fwrite(&attr, 2, 1, f);
    }
    bool ok = std::fclose(f) == 0;
    return ok ? "" : "STL ファイルの書き込みに失敗しました";
  } catch (const Standard_Failure& e) {
    return std::string("STL 出力エラー: ") + e.what();
  } catch (...) {
    return "STL 出力エラー";
  }
}

}  // namespace pcad
