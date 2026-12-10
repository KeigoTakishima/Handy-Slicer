// PocketCAD: assemblies and print orientation (see assembly.h).
#include "assembly.h"

#include <algorithm>
#include <cmath>
#include <map>

#include <BRepBndLib.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRep_Builder.hxx>
#include <BRep_Tool.hxx>
#include <Bnd_Box.hxx>
#include <Poly_Triangulation.hxx>
#include <STEPCAFControl_Writer.hxx>
#include <Interface_Static.hxx>
#include <Standard_Failure.hxx>
#include <TDataStd_Name.hxx>
#include <TDF_Label.hxx>
#include <TDocStd_Document.hxx>
#include <TopExp_Explorer.hxx>
#include <TopLoc_Location.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Compound.hxx>
#include <TopoDS_Face.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <gp_Ax1.hxx>
#include <gp_Quaternion.hxx>

namespace pcad {

gp_Trsf trsfOf(const Mat34& m) {
  gp_Trsf t;
  t.SetValues(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8], m[9], m[10], m[11]);
  return t;
}

TopoDS_Shape assemble(const std::vector<TopoDS_Shape>& shapes, const std::vector<Mat34>& mats) {
  BRep_Builder b;
  TopoDS_Compound c;
  b.MakeCompound(c);
  for (size_t i = 0; i < shapes.size() && i < mats.size(); ++i) {
    if (shapes[i].IsNull()) continue;
    b.Add(c, shapes[i].Moved(TopLoc_Location(trsfOf(mats[i]))));
  }
  return c;
}

std::string exportStepAssembly(const std::vector<TopoDS_Shape>& parts, const std::vector<std::string>& partNames,
                               const std::vector<int>& instPart, const std::vector<Mat34>& mats,
                               const std::string& asmName, const std::string& path) {
  try {
    Handle(XCAFApp_Application) app = XCAFApp_Application::GetApplication();
    Handle(TDocStd_Document) doc;
    app->NewDocument("MDTV-XCAF", doc);
    Handle(XCAFDoc_ShapeTool) st = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
    TDF_Label top = st->NewShape();
    TDataStd_Name::Set(top, TCollection_ExtendedString(asmName.c_str(), true));
    std::vector<TDF_Label> labels(parts.size());
    for (size_t i = 0; i < parts.size(); ++i) {
      if (parts[i].IsNull()) continue;
      labels[i] = st->AddShape(parts[i], false);
      if (i < partNames.size()) TDataStd_Name::Set(labels[i], TCollection_ExtendedString(partNames[i].c_str(), true));
    }
    int n = 0;
    for (size_t k = 0; k < instPart.size() && k < mats.size(); ++k) {
      int p = instPart[k];
      if (p < 0 || p >= (int)parts.size() || labels[p].IsNull()) continue;
      st->AddComponent(top, labels[p], TopLoc_Location(trsfOf(mats[k])));
      ++n;
    }
    if (n == 0) return "部品がありません";
    st->UpdateAssemblies();
    Interface_Static::SetCVal("write.step.unit", "MM");
    Interface_Static::SetCVal("write.step.schema", "AP214IS");
    STEPCAFControl_Writer w;
    w.SetNameMode(true);
    if (!w.Transfer(doc, STEPControl_AsIs)) return "STEP 変換に失敗しました";
    if (w.Write(path.c_str()) != IFSelect_RetDone) return "STEP ファイルの書き込みに失敗しました";
    app->Close(doc);
    return "";
  } catch (const Standard_Failure& e) {
    return std::string("STEP 出力エラー: ") + e.what();
  } catch (...) {
    return "STEP 出力エラー";
  }
}

gp_Trsf downToMinusZ(double dx, double dy, double dz) {
  gp_Vec d(dx, dy, dz);
  gp_Trsf t;
  if (d.Magnitude() < 1e-9) return t;
  d.Normalize();
  gp_Vec z(0, 0, -1);
  double c = std::max(-1.0, std::min(1.0, d.Dot(z)));
  if (c > 1 - 1e-12) return t;
  if (c < -1 + 1e-12) {
    // upside down: half a turn about X
    t.SetRotation(gp_Ax1(gp_Pnt(0, 0, 0), gp_Dir(1, 0, 0)), M_PI);
    return t;
  }
  gp_Vec ax = d.Crossed(z);
  t.SetRotation(gp_Ax1(gp_Pnt(0, 0, 0), gp_Dir(ax)), std::acos(c));
  return t;
}

namespace {
struct Tri {
  gp_XYZ c, n;  // centre, outward unit normal
  double a;     // area
};
}  // namespace

std::vector<OrientCandidate> orientations(const TopoDS_Shape& s, double angleDeg) {
  std::vector<OrientCandidate> out;
  if (s.IsNull()) return out;
  Bnd_Box bb;
  BRepBndLib::Add(s, bb);
  if (bb.IsVoid()) return out;
  double x0, y0, z0, x1, y1, z1;
  bb.Get(x0, y0, z0, x1, y1, z1);
  double diag = std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
  BRepMesh_IncrementalMesh(s, std::max(0.05, diag * 2e-3), false, 0.3, true);
  std::vector<Tri> tris;
  std::vector<gp_XYZ> pts;
  for (TopExp_Explorer ex(s, TopAbs_FACE); ex.More(); ex.Next()) {
    TopoDS_Face f = TopoDS::Face(ex.Current());
    TopLoc_Location loc;
    Handle(Poly_Triangulation) T = BRep_Tool::Triangulation(f, loc);
    if (T.IsNull()) continue;
    bool rev = f.Orientation() == TopAbs_REVERSED;
    gp_Trsf tr = loc.Transformation();
    for (int i = 1; i <= T->NbNodes(); ++i) pts.push_back(T->Node(i).Transformed(tr).XYZ());
    for (int i = 1; i <= T->NbTriangles(); ++i) {
      int a, b, c;
      T->Triangle(i).Get(a, b, c);
      gp_XYZ p = T->Node(a).Transformed(tr).XYZ(), q = T->Node(b).Transformed(tr).XYZ(), r = T->Node(c).Transformed(tr).XYZ();
      gp_XYZ n = (q - p).Crossed(r - p);
      double l = n.Modulus();
      if (l < 1e-12) continue;
      if (rev) n.Reverse();
      tris.push_back({(p + q + r) / 3, n / l, l / 2});
    }
  }
  if (tris.empty()) return out;

  // directions to try: the six axes and the normals of the largest flat areas (laid on the plate)
  std::vector<gp_XYZ> dirs = {{0, 0, -1}, {0, 0, 1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};
  std::map<std::array<int, 3>, std::pair<gp_XYZ, double>> groups;
  double total = 0;
  for (const Tri& t : tris) {
    std::array<int, 3> key = {(int)std::lround(t.n.X() * 50), (int)std::lround(t.n.Y() * 50), (int)std::lround(t.n.Z() * 50)};
    auto& g = groups[key];
    g.first += t.n * t.a;
    g.second += t.a;
    total += t.a;
  }
  std::vector<std::pair<double, gp_XYZ>> big;
  for (auto& kv : groups)
    if (kv.second.second > total * 0.01) big.push_back({kv.second.second, kv.second.first / kv.second.first.Modulus()});
  std::sort(big.begin(), big.end(), [](const auto& a, const auto& b) { return a.first > b.first; });
  for (size_t i = 0; i < big.size() && i < 16; ++i) {
    bool dup = false;
    for (const gp_XYZ& d : dirs) if (d.Dot(big[i].second) > 0.999) dup = true;
    if (!dup) dirs.push_back(big[i].second);
  }

  double cosT = std::cos(std::max(1.0, std::min(89.0, angleDeg)) * M_PI / 180);
  for (const gp_XYZ& d : dirs) {
    // height measured upwards (against d)
    double hmin = 1e300, hmax = -1e300;
    for (const gp_XYZ& p : pts) { double h = -p.Dot(d); hmin = std::min(hmin, h); hmax = std::max(hmax, h); }
    OrientCandidate c;
    c.dx = d.X(); c.dy = d.Y(); c.dz = d.Z();
    c.height = hmax - hmin;
    for (const Tri& t : tris) {
      double down = t.n.Dot(d);  // 1: facing straight down
      double h = -t.c.Dot(d) - hmin;
      if (down > 0.995 && h < 0.05) { c.contactMm2 += t.a; continue; }
      if (down > cosT && h > 0.2) c.supportMm3 += t.a * down * h;
    }
    out.push_back(c);
  }
  // least support first; a part must rest on something, the lower one wins a near tie
  double minContact = std::min(20.0, total * 0.002);
  std::sort(out.begin(), out.end(), [&](const OrientCandidate& a, const OrientCandidate& b) {
    bool sa = a.contactMm2 >= minContact, sb = b.contactMm2 >= minContact;
    if (sa != sb) return sa;
    double ta = a.supportMm3 + 0.5 * a.height, tb = b.supportMm3 + 0.5 * b.height;
    return ta < tb;
  });
  return out;
}

}  // namespace pcad
