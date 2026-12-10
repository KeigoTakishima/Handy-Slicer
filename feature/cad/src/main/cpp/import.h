// PocketCAD: STEP / STL files read into solids, for the 読み込み feature ("import|file=<path>").
// STEP: its solids (closed shells of loose faces are sewn into solids). STL: the triangles become flat faces
// sharing their edges (coplanar ones merged), a closed mesh is needed. Results are cached by path, size and time.
#pragma once
#include <string>
#include <TopoDS_Shape.hxx>

namespace pcad {

// the solid(s) of the file; null with [err] set (Japanese) when it cannot be read
TopoDS_Shape loadImport(const std::string& path, std::string& err);

}  // namespace pcad
