"""Prints the ONNX Runtime library and the Magika model installed by pip, one per line."""

import pathlib
import sysconfig

site = pathlib.Path(sysconfig.get_path("purelib"))
capi = site / "onnxruntime" / "capi"
names = ("onnxruntime.dll", "libonnxruntime.so.*", "libonnxruntime.*.dylib")
print(next(p for name in names for p in sorted(capi.glob(name))).as_posix())
print((site / "magika" / "models" / "standard_v3_3" / "model.onnx").as_posix())
