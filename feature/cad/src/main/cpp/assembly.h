// PocketCAD: assemblies (parts placed together) and the print orientation that needs the least support.
#pragma once

#include <array>
#include <string>
#include <vector>

#include <TopoDS_Shape.hxx>
#include <gp_Trsf.hxx>

namespace pcad {

// a rigid placement: 3 x 4 row-major (rotation | translation)
using Mat34 = std::array<double, 12>;
gp_Trsf trsfOf(const Mat34& m);

// the parts' shapes, each placed by its matrix, as one compound
TopoDS_Shape assemble(const std::vector<TopoDS_Shape>& shapes, const std::vector<Mat34>& mats);

// STEP with the assembly structure: each part once (named), placed as instances [instPart] with [mats]
std::string exportStepAssembly(const std::vector<TopoDS_Shape>& parts, const std::vector<std::string>& partNames,
                               const std::vector<int>& instPart, const std::vector<Mat34>& mats,
                               const std::string& asmName, const std::string& path);

// print orientation: for the down directions tried, the support volume they would need (overhangs steeper
// than [angleDeg] from the horizontal, carried down to the plate), best first.
struct OrientCandidate {
  double dx = 0, dy = 0, dz = -1;  // the direction that points down onto the plate
  double supportMm3 = 0;           // estimated support volume
  double contactMm2 = 0;           // area resting on the plate
  double height = 0;               // print height
};
std::vector<OrientCandidate> orientations(const TopoDS_Shape& s, double angleDeg);

// the rotation that turns [down] to -Z (about the origin)
gp_Trsf downToMinusZ(double dx, double dy, double dz);

}  // namespace pcad
