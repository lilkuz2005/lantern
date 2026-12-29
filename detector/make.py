"""Makes watch-1.onnx, the small spaghetti detector Lantern downloads, from Obico's failure detection model (AGPL-3.0).

Get model-weights-5a6b1be1fa.onnx from the ml-models-2026-11-23 release of github.com/TheSpaghettiDetective/obico-server.
Then: pip install onnx onnxruntime opencv-python numpy
      python make.py model-weights-5a6b1be1fa.onnx folder-of-pictures
The pictures (a few hundred, good prints and failed ones) only set the number ranges. Nothing is trained.
Different pictures give a file that works alike but has another SHA-256, so change it in Watch.kt too.
"""
import glob, os, sys
import cv2, numpy as np, onnx
from onnx import version_converter
from onnxruntime.quantization import CalibrationDataReader, QuantFormat, QuantType, quantize_static
from onnxruntime.quantization.shape_inference import quant_pre_process

source, pictures = sys.argv[1:3]
onnx.save(version_converter.convert_version(onnx.load(source), 13), "opset13.onnx")  # per-channel int8 needs opset 13
quant_pre_process("opset13.onnx", "ready.onnx", skip_symbolic_shape=True)
name = onnx.load("ready.onnx").graph.input[0].name

class Pictures(CalibrationDataReader):
    def __init__(self): self.files = iter(sorted(glob.glob(os.path.join(pictures, "*"))))
    def get_next(self):
        for f in self.files:
            image = cv2.imread(f)
            if image is not None:
                return {name: cv2.cvtColor(cv2.resize(image, (416, 416)), cv2.COLOR_BGR2RGB).astype(np.float32).transpose(2, 0, 1)[None] / 255}
        return None

quantize_static("ready.onnx", "watch-1.onnx", Pictures(), quant_format=QuantFormat.QDQ, per_channel=True,
                activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8, op_types_to_quantize=["Conv"])
print(os.path.getsize("watch-1.onnx") / 1e6, "MB")
