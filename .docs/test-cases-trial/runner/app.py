"""What had to be written for this app: how to put a state in, how to do an action, where to look."""
import json,re,time,subprocess,datetime as dt,shlex
from ui import UI,sh
PK="org.tasks"; A="/data/data/org.tasks"; DB=A+"/databases/database"
PREF=A+"/shared_prefs/org.tasks_preferences.xml"
DAY=86400000
class App(UI):
    def __init__(s,ser):
        super().__init__(ser); s.cols={}; s.tz=s.sh("getprop persist.sys.timezone").strip() or "GMT"
    # ---- database
    def sql(s,q,json_=True):
        p=subprocess.run(["adb","-s",s.ser,"shell",f"sqlite3 {'-json' if json_ else ''} {DB}"],input=".timeout 3000\n"+q+"\n",capture_output=True,text=True,timeout=60)
        if p.stderr.strip() or "Error" in p.stdout[:20]: raise RuntimeError(p.stderr+p.stdout[:300])
        return json.loads(p.stdout) if json_ and p.stdout.strip() else ([] if json_ else p.stdout)
    def save_base(s):
        s.stop(); s.sh(f"rm -rf /data/local/tmp/base; cp -a {A} /data/local/tmp/base")
    def stop(s): s.sh(f"am force-stop {PK}")
    def reset(s,prefs=None):
        s.sh(f"am force-stop {PK}; rm -rf {A}/databases {A}/shared_prefs {A}/files {A}/no_backup; for x in databases shared_prefs files no_backup; do cp -a /data/local/tmp/base/$x {A}/$x; done; content delete --uri content://com.android.calendar/events --where \"_id>0\"; cmd notification cancel_all 2>/dev/null")
        if prefs:
            x=s.sh(f"cat {PREF}")
            for k,v in prefs.items():
                x=re.sub(rf'\s*<\w+ name="{k}"[^>]*?(/>|>[^<]*</\w+>)','',x)
                t={bool:"boolean",int:"int",str:"string"}[type(v)]
                e=f'<string name="{k}">{v}</string>' if t=="string" else f'<{t} name="{k}" value="{str(v).lower()}" />'
                x=x.replace("</map>",e+"\n</map>")
            subprocess.run(["adb","-s",s.ser,"shell",f"cat > {PREF}"],input=x,text=True)
    def columns(s,t):
        if t not in s.cols: s.cols[t]=s.sql(f"pragma table_info({t})")
        return s.cols[t]
    def ins(s,t,row):
        r={}
        for c in s.columns(t):
            n=c["name"]
            if n in row: r[n]=row[n]
            elif c["notnull"] and c["dflt_value"] is None and not c["pk"]: r[n]="" if "TEXT" in c["type"] else 0
        f=lambda v:"null" if v is None else str(int(v)) if isinstance(v,(int,bool)) else str(v) if isinstance(v,float) else "'"+v.replace("'","''")+"'"
        return f"insert into {t}("+",".join(f'"{k}"' for k in r)+") values("+",".join(f(v) for v in r.values())+");"
    def own(s): s.sh(f"chown -R $(stat -c %u:%g {A}) {A}/databases {A}/shared_prefs; restorecon -R {A}")
    # ---- time, in the phone's zone
    def now(s): return int(s.sh("date +%s%3N"))
    def start(s,w=True):
        s.sh(f"am start -W -n {PK}/com.todoroo.astrid.activity.MainActivity")
        if w:
            end=time.time()+15
            while time.time()<end:
                ns=s.nodes()
                if s.find(ns,id="fab"): break
                time.sleep(.2)
            time.sleep(.3)
    # ---- what it shows
    def rows(s,ns=None):
        """The task rows on the screen: title, ticked, and every other text of the row."""
        ns=ns or s.nodes(); out=[]
        for i,n in enumerate(ns):
            if (n.resource_name or "").endswith("/title") or (n.resource_name or "")=="title":
                y=(n.bounds.top,n.bounds.bottom); out.append({"title":n.text,"node":n,"at":n.bounds.top,"x":n.bounds.left,"extra":[]})
        return out
