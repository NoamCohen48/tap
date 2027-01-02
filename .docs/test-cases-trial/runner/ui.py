"""Thin helpers over Tap: read the front window, tap by text/id. Nothing here knows the app."""
import subprocess,time
from tap_e2e import TapClient
def sh(ser,cmd,t=60): return subprocess.run(["adb","-s",ser,"shell",cmd],capture_output=True,text=True,timeout=t).stdout
class UI:
    def __init__(s,ser):
        s.ser=ser; s.cm=TapClient.create(); s.c=s.cm.__enter__(); s.cn=s.c.connect("runner").__enter__(); s.d=s.cn.attach_device(ser)
    def close(s):
        s.d.detach(); s.cm.__exit__(None,None,None)
    def sh(s,cmd,t=60): return sh(s.ser,cmd,t)
    def nodes(s):
        for _ in range(3):
            try: return [n for n in s.d.screen_snapshot(responsive=True,peek=True).nodes if n.window_kind.name=="APPLICATION"]
            except Exception as e: err=e; time.sleep(.5)
        raise err
    @staticmethod
    def label(n): return n.text or n.content_description or ""
    def texts(s,ns=None): return [s.label(n) for n in (ns or s.nodes()) if s.label(n)]
    def find(s,ns,text=None,id=None,has=None):
        for n in ns:
            if id and (n.resource_name or "").rsplit("/",1)[-1]!=id: continue
            l=s.label(n)
            if text is not None and l!=text: continue
            if has is not None and has.lower() not in l.lower(): continue
            return n
    def xy(s,x,y,w=.3): s.sh(f"input tap {int(x)} {int(y)}"); time.sleep(w)
    def tapn(s,n,w=.4):
        b=n.bounds; s.xy((b.left+b.right)/2,(b.top+b.bottom)/2,w)
    def tap(s,w=.4,wait=4,**k):
        end=time.time()+wait
        while True:
            n=s.find(s.nodes(),**k)
            if n: s.tapn(n,w); return True
            if time.time()>end: return False
            time.sleep(.25)
def dump(u):
    for n in u.nodes():
        f=",".join(x.name for x in n.flags if x.name in("CHECKED","SELECTED","CLICKABLE","CHECKABLE"))
        if u.label(n) or n.resource_name or "CLICKABLE" in f:
            b=n.bounds; print(" "*n.depth,(n.class_name or"").split(".")[-1],(n.resource_name or"").split("/")[-1],repr(u.label(n))[:90],(b.left,b.top,b.right,b.bottom),f)
