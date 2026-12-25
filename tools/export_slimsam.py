"""SlimSAM-77（輪郭を取るモデル）を LiteRT に変換する。入力は 512×512 の RGB（0〜255）と枠の画素、出力は 128×128 の値（0 より上が物）と自信。

使い方: python3 tools/export_slimsam.py <nielsr/slimsam-77-uniform のフォルダ> <出力先.tflite>
要る物: pip install torch transformers litert-torch litert-quantizer
"""
import sys
import torch,litert_torch
from transformers import SamModel
F=torch.nn.functional; N=512
m=SamModel.from_pretrained(sys.argv[1],attn_implementation='eager').eval(); e=m.vision_encoder
e.pos_embed=torch.nn.Parameter(F.interpolate(e.pos_embed.permute(0,3,1,2),(32,32),mode='bicubic').permute(0,2,3,1))
e.patch_embed.image_size=(N,N); m.prompt_encoder.input_image_size=N; m.prompt_encoder.image_embedding_size=(32,32)
m.config.prompt_encoder_config.image_size=N; m.config.vision_config.image_size=N; m.config.prompt_encoder_config.image_embedding_size=32
class W(torch.nn.Module):
    def __init__(s): super().__init__(); s.m=m; s.register_buffer('pe',m.get_image_wide_positional_embeddings().detach())
    def forward(s,rgb,box):   # rgb: 1,512,512,3 の 0〜255  box: 1,4 の画素
        x=(rgb-torch.tensor([123.675,116.28,103.53]))/torch.tensor([58.395,57.12,57.375])
        o=s.m(image_embeddings=s.m.vision_encoder(x.permute(0,3,1,2)).last_hidden_state,input_boxes=box[:,None],image_positional_embeddings=s.pe,multimask_output=False)
        return o.pred_masks[:,0,0],o.iou_scores[:,0,0]
w=W().eval(); a=(torch.rand(1,512,512,3)*255,torch.tensor([[40.,30.,470.,480.]]))
litert_torch.convert(w,a).export(sys.argv[2])

# 重みを半精度にして、大きさを半分にする
from litert_quantizer import quantizer
from litert_quantizer.qtyping import *
q=quantizer.Quantizer(sys.argv[2])
q.update_quantization_recipe(regex='.*',operation_name=TFLOperationName.ALL_SUPPORTED,op_config=OpQuantizationConfig(weight_tensor_config=TensorQuantizationConfig(num_bits=16,dtype=TensorDataType.FLOAT),compute_precision=ComputePrecision.FLOAT),algorithm_key='float_casting')
q.quantize().export_model(sys.argv[2],overwrite=True)
