"""D-FINE-S（Objects365）を、スマホの LiteRT で動く2つのファイルにする。
前半＝GPU（映像→特徴の地図3枚）、後半＝CPU（地図→枠と種類）。後半は細かく場所を拾う計算で、GPU だと遅く、答えが狂う機種もある。

使い方: python3 tools/export_dfine.py <元のモデルのフォルダ> <出力の頭> 480 300 <a|b>
元のモデル: https://huggingface.co/ustc-community/dfine-small-obj365 の 2f6da2b7f591abc61a55beda9debd67aca3ef4d3（Apache 2.0）
要る物: pip install torch==2.16.0 litert-torch==0.12.0 transformers==5.27.1
"""
import sys, time, warnings, torch, litert_torch
from transformers import DFineForObjectDetection
warnings.filterwarnings('ignore')
src, out, Z, Q = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4])
full = DFineForObjectDetection.from_pretrained(src, attn_implementation='eager').eval()
orig = DFineForObjectDetection.from_pretrained(src, attn_implementation='eager').eval(); orig.config.num_queries = orig.model.config.num_queries = Q
full.config.num_queries = Q; m = full.model; m.config.num_queries = Q

# 入力の大きさは決まっているので、大きさだけで決まる値は先に計算して埋め込む
import transformers.models.d_fine.modeling_d_fine as D
D.torch_compilable_check = lambda *a, **k: None
W = D.weighting_function(full.config.max_num_bins, m.decoder.up, m.decoder.reg_scale).detach().clone()
D.weighting_function = lambda *a: W
for l in m.encoder.modules():
    if isinstance(l, D.DFineSinePositionEmbedding):
        l.register_buffer('fixed', l(width=Z // 32, height=Z // 32, device=torch.device('cpu'), dtype=torch.float32).detach().clone())
        l.forward = lambda *a, _l=l, **k: _l.fixed
AN, VM = m.generate_anchors(tuple((Z // s, Z // s) for s in full.config.feat_strides)); AN, VM = AN.clone(), VM.clone()
m.generate_anchors = lambda *a, **k: (AN, VM)

# 標準の変換だと、スマホの CPU に無い並べ替え（STABLEHLO_SORT）になる
_topk = torch.topk
def topk(x, k, dim=-1, **kw):
    if kw: return _topk(x, k, dim=dim, **kw)   # topk_v2 の中から呼ばれたとき
    v, i = torch.ops.tfl.topk_v2(x, k)
    return v, i.long()
torch.topk = topk
torch.Tensor.topk = topk

def sample(value, shapes, loc, weights, points, method='default'):
    """地図から特徴を拾う（変形アテンション）。本家の grid_sample と同じ計算を、行番号で行ごと拾う形に書き直した"""
    _, n, H, C = value.shape; q = loc.shape[1]
    flat = value.reshape(n * H, C)                                   # 行 = 地図の場所 × ヘッド
    loc = loc.reshape(q * H, sum(points), 2)
    head = torch.arange(H).repeat(q).reshape(q * H, 1)
    got, start, p0 = [], 0, 0
    for (h, w), p in zip(shapes, points):
        x = loc[:, p0:p0 + p, 0] * w - 0.5; y = loc[:, p0:p0 + p, 1] * h - 0.5
        x0, y0 = torch.floor(x), torch.floor(y); fx, fy = x - x0, y - y0
        s = 0
        for dx, dy, k in ((0, 0, (1 - fx) * (1 - fy)), (1, 0, fx * (1 - fy)), (0, 1, (1 - fx) * fy), (1, 1, fx * fy)):
            xi, yi = x0 + dx, y0 + dy
            cx, cy = xi.clamp(0, w - 1), yi.clamp(0, h - 1)
            k = k * (1 - (xi - cx).abs().clamp(max=1)) * (1 - (yi - cy).abs().clamp(max=1))   # 外は 0
            i = ((cy * w + cx).int() + start) * H + head.int()
            s = s + torch.index_select(flat, 0, i.reshape(-1)).reshape(q * H, p, C) * k[..., None]
        got.append(s); start += h * w; p0 += p
    out = (torch.cat(got, 1) * weights.reshape(q * H, sum(points), 1)).sum(1)
    return out.reshape(1, q, H * C)
for l in m.decoder.layers: l.encoder_attn.ms_deformable_attn_core = sample

class A(torch.nn.Module):
    def __init__(s): super().__init__(); s.m = m
    def forward(s, x):
        f = s.m.backbone(x, torch.ones((1, Z, Z)))
        p = [s.m.encoder_input_proj[i](v[0]) for i, v in enumerate(f)]
        return tuple(s.m.decoder_input_proj[i](v) for i, v in enumerate(s.m.encoder(p).last_hidden_state))

class B(torch.nn.Module):
    """本家 DFineModel.forward の後半。枠の下書きを全部の場所ではなく、選んだ Q 個だけで計算する（答えは同じ）"""
    def __init__(s): super().__init__(); s.f = full
    def forward(s, *maps):
        shapes = [tuple(v.shape[-2:]) for v in maps]
        src = torch.cat([v.flatten(2).transpose(1, 2) for v in maps], 1)
        mem = m.enc_output(VM.float() * src)
        _, top = torch.topk(m.enc_score_head(mem).max(-1).values, Q)
        top = top.reshape(-1).int()
        t = torch.index_select(mem, 1, top)
        ref = m.enc_bbox_head(t) + torch.index_select(AN, 1, top)
        o = m.decoder(inputs_embeds=t, encoder_hidden_states=src, reference_points=ref, spatial_shapes=torch.tensor(shapes), spatial_shapes_list=shapes)
        return o.intermediate_reference_points[:, -1], o.intermediate_logits[:, -1]
x = torch.rand(1, 3, Z, Z)
with torch.no_grad():
    ref = orig(pixel_values=x)
    a = A().eval(); fa = a(x); print([tuple(t.shape) for t in fa])
    b = B().eval()
    r = b(*fa); print('torch 前半+後半 と 本家の差', float((r[0]-ref.pred_boxes).abs().max()), float((r[1]-ref.logits).abs().max()))
    part = sys.argv[5]
    t = time.time()
    if part == 'a':
        litert_torch.convert(a, (x,)).export(out + '_a.tflite')
    else:
        litert_torch.convert(b, tuple(t.clone() for t in fa)).export(out + '_b.tflite')
    print(part, 'ok', round(time.time() - t), '秒')
