// PocketCAD: 計測 (measuring the part). Picks are (type, x, y, z): type 0 vertex, 1 edge, 2 face, at the point
// tapped; each is matched to the nearest vertex / edge / face of that kind. The result is JSON: per pick what it is
// (point; edge length, radius of a circle; face area, plane normal, cylinder radius) and, for two picks, the
// shortest distance between them (its ends and dx / dy / dz), the distance of two centres / axes, and the angle.
#pragma once
#include <array>
#include <string>
#include <vector>
#include <TopoDS_Shape.hxx>

namespace pcad {

// アセンブリの拘束: the face of [s] nearest (x, y, z): [type (1 plane, 2 cylinder, 0 other), origin xyz, direction xyz
// (a plane's outward normal / a cylinder's axis), radius]; origin: the point on the face (plane) or on the axis (cylinder)
std::vector<double> faceInfo(const TopoDS_Shape& s, double x, double y, double z);

// 1.32, 拘束: what is picked near (x, y, z): an edge within [edgeTol] mm (a circle: its axis; a line: itself) or else the
// nearest face. [filter]: 0 either, 1 faces only, 2 edges only. Result: [kind (1 plane, 2 axis / line, 0 other),
// origin xyz, direction xyz, radius, what (0 face, 1 circle, 2 line), triangles n, segments m], then 9 n (the face's
// triangles) and 6 m (its outline, or the edge) numbers, all in the shape's own frame.
std::vector<double> pickInfo(const TopoDS_Shape& s, double x, double y, double z, double edgeTol, int filter);

std::string measureJson(const TopoDS_Shape& s, const std::vector<std::array<double, 4>>& picks);

}  // namespace pcad
