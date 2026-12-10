// PocketCAD: 計測 (see measure.h).
#include "measure.h"

#include <cmath>
#include <cstdio>
#include <sstream>

#include <BRepAdaptor_Curve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeVertex.hxx>
#include <BRepExtrema_DistShapeShape.hxx>
#include <BRepGProp.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <Poly_Triangulation.hxx>
#include <TopLoc_Location.hxx>
#include <BRepLProp_SLProps.hxx>
#include <BRep_Tool.hxx>
#include <BRepTools.hxx>
#include <Bnd_Box.hxx>
#include <GCPnts_AbscissaPoint.hxx>
#include <GProp_GProps.hxx>
#include <Standard_Failure.hxx>
#include <TopExp_Explorer.hxx>
#include <TopoDS.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Vertex.hxx>
#include <gp_Circ.hxx>
#include <gp_Cylinder.hxx>
#include <gp_Lin.hxx>
#include <gp_Pln.hxx>

namespace pcad {

namespace {

struct Picked {
  int type = 0;  // 0 vertex, 1 edge, 2 face
  TopoDS_Shape sub;
  gp_Pnt at;
  bool hasDir = false;  // a line, a plane's normal or a cylinder's axis
  gp_Dir dir;
  bool dirIsNormal = false;  // the direction is a face normal (not a line / axis)
  bool round = false;  // a circle / arc or a cylinder: its centre / axis
  gp_Pnt centre;
  double radius = 0;
};

std::string num(double v) {
  char b[32];
  std::snprintf(b, sizeof b, "%.6g", std::fabs(v) < 1e-9 ? 0.0 : v);
  return b;
}

std::string pnt(const gp_Pnt& p) { return "[" + num(p.X()) + "," + num(p.Y()) + "," + num(p.Z()) + "]"; }

// the subshape of [type] nearest to [p]
TopoDS_Shape nearest(const TopoDS_Shape& s, TopAbs_ShapeEnum type, const gp_Pnt& p) {
  TopoDS_Vertex v = BRepBuilderAPI_MakeVertex(p).Vertex();
  TopoDS_Shape best;
  double bd = 1e300;
  for (TopExp_Explorer ex(s, type); ex.More(); ex.Next()) {
    Bnd_Box b;
    BRepBndLib::Add(ex.Current(), b);
    if (!b.IsVoid() && b.Distance(Bnd_Box(gp_Pnt(p.X(), p.Y(), p.Z()), gp_Pnt(p.X(), p.Y(), p.Z()))) > bd) continue;
    BRepExtrema_DistShapeShape d(v, ex.Current());
    if (!d.IsDone() || d.NbSolution() == 0) continue;
    if (d.Value() < bd) { bd = d.Value(); best = ex.Current(); }
  }
  return best;
}

}  // namespace

std::vector<double> faceInfo(const TopoDS_Shape& s, double x, double y, double z) {
  std::vector<double> out(8, 0.0);
  try {
    gp_Pnt at(x, y, z);
    TopoDS_Shape sub = nearest(s, TopAbs_FACE, at);
    if (sub.IsNull()) return out;
    TopoDS_Face f = TopoDS::Face(sub);
    BRepAdaptor_Surface a(f);
    TopoDS_Vertex v = BRepBuilderAPI_MakeVertex(at).Vertex();
    BRepExtrema_DistShapeShape d(v, f);
    gp_Pnt on = d.IsDone() && d.NbSolution() > 0 ? d.PointOnShape2(1) : at;
    if (a.GetType() == GeomAbs_Plane) {
      gp_Dir n = a.Plane().Axis().Direction();
      if (f.Orientation() == TopAbs_REVERSED) n.Reverse();
      out = {1, on.X(), on.Y(), on.Z(), n.X(), n.Y(), n.Z(), 0};
    } else if (a.GetType() == GeomAbs_Cylinder) {
      gp_Cylinder cy = a.Cylinder();
      gp_Dir ax = cy.Axis().Direction();
      gp_Pnt o = cy.Location();
      double t = gp_Vec(o, on).Dot(gp_Vec(ax));
      gp_Pnt c = o.Translated(gp_Vec(ax) * t);
      out = {2, c.X(), c.Y(), c.Z(), ax.X(), ax.Y(), ax.Z(), cy.Radius()};
    } else {
      out = {0, on.X(), on.Y(), on.Z(), 0, 0, 1, 0};
    }
  } catch (...) {
  }
  return out;
}

namespace {

// the triangles of face [f] (9 per triangle) and its boundary as segments (6 per segment)
void faceMesh(const TopoDS_Face& f, std::vector<double>& tris, std::vector<double>& segs);

// edge [e] as segments (6 per segment)
void edgeSegs(const TopoDS_Edge& e, std::vector<double>& segs) {
  BRepAdaptor_Curve c(e);
  int n = c.GetType() == GeomAbs_Line ? 1 : 72;
  double t0 = c.FirstParameter(), t1 = c.LastParameter();
  gp_Pnt prev = c.Value(t0);
  for (int i = 1; i <= n; ++i) {
    gp_Pnt q = c.Value(t0 + (t1 - t0) * i / n);
    segs.insert(segs.end(), {prev.X(), prev.Y(), prev.Z(), q.X(), q.Y(), q.Z()});
    prev = q;
  }
}

void faceMesh(const TopoDS_Face& f, std::vector<double>& tris, std::vector<double>& segs) {
  TopLoc_Location loc;
  Handle(Poly_Triangulation) T = BRep_Tool::Triangulation(f, loc);
  if (T.IsNull()) {
    Bnd_Box b;
    BRepBndLib::Add(f, b);
    double x0, y0, z0, x1, y1, z1;
    b.Get(x0, y0, z0, x1, y1, z1);
    double diag = std::sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
    BRepMesh_IncrementalMesh(f, std::max(0.02, diag * 2e-3), false, 0.3, true);
    T = BRep_Tool::Triangulation(f, loc);
  }
  if (!T.IsNull()) {
    gp_Trsf tr = loc.Transformation();
    for (int i = 1; i <= T->NbTriangles(); ++i) {
      int a, b, c;
      T->Triangle(i).Get(a, b, c);
      for (int k : {a, b, c}) {
        gp_Pnt p = T->Node(k).Transformed(tr);
        tris.insert(tris.end(), {p.X(), p.Y(), p.Z()});
      }
    }
  }
  for (TopExp_Explorer ex(f, TopAbs_EDGE); ex.More(); ex.Next()) edgeSegs(TopoDS::Edge(ex.Current()), segs);
}

}  // namespace

std::vector<double> pickInfo(const TopoDS_Shape& s, double x, double y, double z, double edgeTol, int filter) {
  std::vector<double> head(11, 0.0), tris, segs;
  try {
    gp_Pnt at(x, y, z);
    TopoDS_Vertex v = BRepBuilderAPI_MakeVertex(at).Vertex();
    bool done = false;
    // an edge near the point (unless faces only): a circle -> its axis, a line -> itself
    if (filter != 1) {
      TopoDS_Shape es = nearest(s, TopAbs_EDGE, at);
      if (!es.IsNull()) {
        TopoDS_Edge e = TopoDS::Edge(es);
        BRepExtrema_DistShapeShape d(v, e);
        double dist = d.IsDone() && d.NbSolution() > 0 ? d.Value() : 1e300;
        BRepAdaptor_Curve c(e);
        bool usable = c.GetType() == GeomAbs_Circle || c.GetType() == GeomAbs_Line;
        if (usable && (dist <= edgeTol || filter == 2)) {
          if (c.GetType() == GeomAbs_Circle) {
            gp_Circ ci = c.Circle();
            gp_Pnt o = ci.Location();
            gp_Dir ax = ci.Axis().Direction();
            head = {2, o.X(), o.Y(), o.Z(), ax.X(), ax.Y(), ax.Z(), ci.Radius(), 1, 0, 0};
          } else {
            gp_Lin l = c.Line();
            gp_Pnt on = d.IsDone() && d.NbSolution() > 0 ? d.PointOnShape2(1) : l.Location();
            gp_Dir dir = l.Direction();
            head = {2, on.X(), on.Y(), on.Z(), dir.X(), dir.Y(), dir.Z(), 0, 2, 0, 0};
          }
          edgeSegs(e, segs);
          done = true;
        }
      }
    }
    if (!done && filter != 2) {
      std::vector<double> fi = faceInfo(s, x, y, z);
      TopoDS_Shape fs = nearest(s, TopAbs_FACE, at);
      for (int i = 0; i < 8; ++i) head[i] = fi[i];
      head[8] = 0;
      if (!fs.IsNull()) faceMesh(TopoDS::Face(fs), tris, segs);
    }
  } catch (...) {
  }
  head[9] = (double)(tris.size() / 9);
  head[10] = (double)(segs.size() / 6);
  head.insert(head.end(), tris.begin(), tris.end());
  head.insert(head.end(), segs.begin(), segs.end());
  return head;
}

std::string measureJson(const TopoDS_Shape& s, const std::vector<std::array<double, 4>>& picks) {
  std::ostringstream js;
  js << "{\"picks\":[";
  std::vector<Picked> ps;
  try {
    for (const auto& q : picks) {
      Picked k;
      k.type = (int)q[0];
      k.at = gp_Pnt(q[1], q[2], q[3]);
      TopAbs_ShapeEnum t = k.type == 0 ? TopAbs_VERTEX : k.type == 1 ? TopAbs_EDGE : TopAbs_FACE;
      k.sub = nearest(s, t, k.at);
      if (k.sub.IsNull()) continue;
      if (!ps.empty()) js << ",";
      js << "{";
      if (k.type == 0) {
        k.at = BRep_Tool::Pnt(TopoDS::Vertex(k.sub));
        js << "\"kind\":\"vertex\",\"point\":" << pnt(k.at);
      } else if (k.type == 1) {
        TopoDS_Edge e = TopoDS::Edge(k.sub);
        BRepAdaptor_Curve c(e);
        double len = GCPnts_AbscissaPoint::Length(c);
        js << "\"kind\":\"edge\",\"length\":" << num(len);
        if (c.GetType() == GeomAbs_Line) {
          k.hasDir = true;
          k.dir = c.Line().Direction();
          js << ",\"curve\":\"line\",\"dir\":[" << num(k.dir.X()) << "," << num(k.dir.Y()) << "," << num(k.dir.Z()) << "]";
        } else if (c.GetType() == GeomAbs_Circle) {
          gp_Circ ci = c.Circle();
          k.round = true;
          k.centre = ci.Location();
          k.radius = ci.Radius();
          k.hasDir = true;
          k.dir = ci.Axis().Direction();
          js << ",\"curve\":\"circle\",\"radius\":" << num(ci.Radius()) << ",\"centre\":" << pnt(ci.Location());
        } else {
          js << ",\"curve\":\"other\"";
        }
      } else {
        TopoDS_Face f = TopoDS::Face(k.sub);
        GProp_GProps g;
        BRepGProp::SurfaceProperties(f, g);
        BRepAdaptor_Surface a(f);
        js << "\"kind\":\"face\",\"area\":" << num(g.Mass());
        if (a.GetType() == GeomAbs_Plane) {
          gp_Dir n = a.Plane().Axis().Direction();
          if (f.Orientation() == TopAbs_REVERSED) n.Reverse();
          k.hasDir = true;
          k.dirIsNormal = true;
          k.dir = n;
          js << ",\"surface\":\"plane\",\"normal\":[" << num(n.X()) << "," << num(n.Y()) << "," << num(n.Z()) << "]";
        } else if (a.GetType() == GeomAbs_Cylinder) {
          gp_Cylinder cy = a.Cylinder();
          k.round = true;
          k.radius = cy.Radius();
          k.hasDir = true;
          k.dir = cy.Axis().Direction();
          // the axis point nearest the tap
          gp_Lin ax(cy.Axis());
          gp_Pnt o = cy.Location();
          double t = gp_Vec(o, k.at).Dot(gp_Vec(ax.Direction()));
          k.centre = o.Translated(gp_Vec(ax.Direction()) * t);
          js << ",\"surface\":\"cylinder\",\"radius\":" << num(cy.Radius());
        } else {
          js << ",\"surface\":\"other\"";
        }
      }
      js << "}";
      ps.push_back(k);
    }
    js << "]";
    if (ps.size() == 2) {
      const Picked& a = ps[0];
      const Picked& b = ps[1];
      BRepExtrema_DistShapeShape d(a.sub, b.sub);
      if (d.IsDone() && d.NbSolution() > 0) {
        gp_Pnt p1 = d.PointOnShape1(1), p2 = d.PointOnShape2(1);
        js << ",\"distance\":" << num(d.Value()) << ",\"p1\":" << pnt(p1) << ",\"p2\":" << pnt(p2)
           << ",\"dx\":" << num(p2.X() - p1.X()) << ",\"dy\":" << num(p2.Y() - p1.Y()) << ",\"dz\":" << num(p2.Z() - p1.Z());
      }
      if (a.round && b.round) {
        js << ",\"centres\":" << num(a.centre.Distance(b.centre)) << ",\"c1\":" << pnt(a.centre) << ",\"c2\":" << pnt(b.centre);
      }
      if (a.hasDir && b.hasDir) {
        double ang = a.dir.Angle(b.dir) * 180 / M_PI;  // 0..180
        // between lines / axes: the smaller angle; a face and a line: the line's angle to the face
        bool lineA = !a.dirIsNormal, lineB = !b.dirIsNormal;
        if (lineA == lineB) ang = std::min(ang, 180 - ang);  // lines / axes, or two faces (parallel = 0)
        else ang = std::fabs(90 - std::min(ang, 180 - ang));  // a line and a face: the line's slope to the face
        js << ",\"angle\":" << num(ang);
      }
    }
  } catch (const Standard_Failure& e) {
    return std::string("{\"error\":\"計測できませんでした\"}");
  } catch (...) {
    return std::string("{\"error\":\"計測できませんでした\"}");
  }
  js << "}";
  return js.str();
}

}  // namespace pcad
