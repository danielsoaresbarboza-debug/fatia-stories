"""Prova de que nada se perdeu: os quadros das partes, em sequência, têm de ser idênticos aos do original."""
import glob, json, subprocess, sys, time
orig, saida = sys.argv[1:3]
def pk(f, t):
    r = subprocess.run(["ffprobe","-v","error","-select_streams",t,"-show_packets","-show_data_hash","md5","-show_entries","packet=pts_time,data_hash","-of","json",f],capture_output=True,text=True,check=True)
    return json.loads(r.stdout)["packets"]
def info(f):
    r = subprocess.run(["ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=codec_name,width,height,avg_frame_rate,pix_fmt:format=duration","-of","json",f],capture_output=True,text=True,check=True)
    return json.loads(r.stdout)
CASOS = {"h264":(1_000_000_000,58),"hevc":(1_100_000_000,58),"bframes":(1_200_000_000,20),"mudo":(1_300_000_000,20),
  "osmo1080":(1_600_000_000,20),"osmo2k":(1_610_000_000,20),"fala":(1_620_000_000,20),"mudo+bframes":(1_630_000_000,20),"hevc/":(1_640_000_000,20)}
ruim = False
for nome,(ts,lim) in CASOS.items():
    q = time.strftime("%d%m_%H%M%S", time.gmtime(ts))
    ps = sorted(glob.glob(f"{saida}/Story_{q}_*.mp4"))
    trecho = nome.endswith("/")                     # aparado: as partes têm de ser um pedaço contínuo do original
    os_ = [f"{orig}/{x}.mp4" for x in nome.strip("/").split("+")]; a = info(os_[0])
    durs = [float(info(p)["format"]["duration"]) for p in ps]
    ok = {"tem partes": len(ps) > 1, "limite": all(d <= lim + .1 for d in durs)}
    for t in "va":
        # pts < 0 = bloco de preparação do codificador de som, anterior ao início do vídeo: o tocador já o descarta.
        A = [x["data_hash"] for o in os_ for x in pk(o,t) if float(x["pts_time"]) >= 0]; B = [x["data_hash"] for p in ps for x in pk(p,t)]
        if trecho and B and B[0] in A: k = A.index(B[0]); A = A[k:k+len(B)]
        ok[f"{t}: {len(B)}/{len(A)} iguais"] = A == B
        if A != B: print("  primeira diferença", next((i for i,(x,y) in enumerate(zip(A,B)) if x!=y), "tamanho"))
    for p in ps:
        b = info(p)["streams"][0]; c = a["streams"][0]
        if len(os_) == 1 and any(b[k] != c[k] for k in ("codec_name","width","height","pix_fmt")): ok["formato"] = False
        e = subprocess.run(["ffmpeg","-v","error","-i",p,"-f","null","-"],capture_output=True,text=True).stderr
        if e.strip(): ok["decodifica"] = False; print(p, e[:400])
        v = pk(p,"v"); s = pk(p,"a")
        if s and abs(float(s[0]["pts_time"]) - min(float(x["pts_time"]) for x in v)) > .1: ok["sincronia"] = False
    if ps: q = info(ps[0])["streams"][0]; print(" ", q["codec_name"], q["width"], q["height"], q["pix_fmt"], q["avg_frame_rate"], "original", a["streams"][0]["avg_frame_rate"])
    print(nome, [round(d,2) for d in durs], ok)
    ruim |= not all(ok.values())
sys.exit(ruim)
