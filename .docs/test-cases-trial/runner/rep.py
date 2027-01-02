import json,sys,collections
doors=collections.defaultdict(dict)
g=collections.OrderedDict(); n=0;s=0
for f in sys.argv[1:]:
    for l in open(f):
        r=json.loads(l); n+=1; s+=r["secs"]
        if r["prog"] in("list","form","notif") and isinstance(r["res"],list): doors[(f,r["i"])][r["prog"]]={(a,b,str(y)) for a,b,x,y in r["res"] if b not in("event","alarms")} | {(a,b,str(y[0] if isinstance(y,list) and y else y)) for a,b,x,y in r["res"] if b=="event"}
        for a,b,d in r["flags"]: g.setdefault((r["prog"],a,b),[]).append((r["i"],d))
for (f,i),d in doors.items():
    for p in("form","notif"):
        if "list" in d and p in d and d[p]!=d["list"]:
            x=sorted(d[p]^d["list"]); g.setdefault(("doors",p+" against list",",".join(sorted({q[1] for q in x}))),[]).append((i,str([(q,p if q in d[p] else "list") for q in x])))
print(n,"runs",round(s),"s")
for k,v in sorted(g.items(),key=lambda x:-len(x[1])): print(len(v),k,[x[0] for x in v][:8]); print("     ",v[0][1][:330]); 
