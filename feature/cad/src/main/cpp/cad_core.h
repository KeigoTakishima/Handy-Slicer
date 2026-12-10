// PocketCAD geometry core (OpenCASCADE based)
// Spec format: one feature per line, "type|key=value|key=value..."
#pragma once
#include <string>
#include <vector>
#include <TopoDS_Shape.hxx>

namespace pcad {

struct BuildResult {
  bool ok = false;
  std::string error;      // human readable (Japanese) message
  int errorFeature = -1;  // index of failing feature line
  TopoDS_Shape shape;
  // per feature: the shape it added or cut on its own (before the booleans; null for the others), so sketches
  // and 中空化 can refer to "edge k / face k of feature i" and find it again after the part changes
  std::vector<TopoDS_Shape> tools;
  // 1.54 per face of [shape] (in TopExp_Explorer order): the feature that made it (-1 not known)
  std::vector<int> faceOwner;
};

struct ShapeInfo {
  double bbox[6] = {0, 0, 0, 0, 0, 0};  // xmin ymin zmin xmax ymax zmax
  double volume = 0;
  double area = 0;
  int solids = 0;
  int faces = 0;
  bool valid = false;
};

struct MeshData {
  std::vector<float> tris;   // per vertex: px py pz nx ny nz (non indexed)
  std::vector<float> edges;  // line segments: x1 y1 z1 x2 y2 z2
  std::vector<float> owners; // 1.54 per triangle: the feature that made its face (-1 not known)
};

BuildResult build(const std::string& spec);
ShapeInfo info(const TopoDS_Shape& shape);
MeshData mesh(const TopoDS_Shape& shape, double linDefl, double angDefl, const std::vector<int>* faceOwner = nullptr);
// the edges of a shape for picking: per edge [n, mid xyz, n points xyz]
std::vector<float> edgeList(const TopoDS_Shape& shape);
// the flat faces of a shape: per face [nx ny nz, cx cy cz, loops, per loop: n, n points xyz] (outer loop first)
std::vector<float> faceList(const TopoDS_Shape& shape);
// the flat faces of a feature's own shape, numbered as references use them: per face
// [nx ny nz, cx cy cz, loops, per loop: n, n points xyz] (loops may be 0)
std::vector<float> toolFaceList(const TopoDS_Shape& shape);
// return empty string on success, otherwise error message
std::string exportStep(const TopoDS_Shape& shape, const std::string& path);
std::string exportStl(const TopoDS_Shape& shape, const std::string& path);

}  // namespace pcad
