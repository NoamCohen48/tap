"""run.py SERIAL OUT PROGRAM[,..] FROM:TO  - does each program on each generated state."""
import sys,json,traceback
from progs import *
def p_look(s,c): 
    s.begin(c,notify=True); s.look(s.s0,"look"); s.same(s.s0,s.snap(),"open and leave","changed"); s.notcheck(s.s0,"look")
    if s.open(s.main): s.save(); s.same(s.s0,s.snap(),"save without a change","changed")
def done(door):
    def p(s,c):
        if c["done"]: return
        s.begin(c,prefs={"show_hidden_tasks":True}); 
        if not s.complete(door): s.flag("complete","cannot reach it by "+door,""); return
        a=s.snap(); s.aftercomplete(s.s0,a,"complete"); s.res=diff(s.s0,a,("elapsedSeconds",))
        if door=="list":
            sn=s.snack(); n=a[s.key]
            if s.s0[s.key]["recurrence"] and not n["completed"] and sn:
                e=says(sn.split(" for ")[-1] if " for " in sn else sn.split(" to ")[-1],n["dueDate"],s.k)
                if e: s.flag("complete","message",e)
            s.look(a,"after completing",form=False)
            if s.tap(text="Undo",wait=1,w=1.2): s.same(s.s0,s.snap(),"complete, undo","not restored",("elapsedSeconds","timerStart"))
            else: s.flag("complete","no undo",sn)
        else: s.leave(); s.look(a,"after completing"); s.notcheck(a,"after completing")
    return p
def s_hidden(c): return c["start"] in("future","future_t") or (c["start"] in("=due","day_before","due_time") and c["due"] in("next40","tomorrow","tomorrow_t","today_later") and not(c["start"]=="day_before" and "tomorrow" in c["due"]))
def p_delete(s,c):
    s.begin(c,prefs={"show_hidden_tasks":True,"show_completed_tasks":True})
    if not s.open(s.main): s.flag("delete","cannot open",""); return
    s.tap(has="Delete task"); 
    for w in("OK","Delete","Yes"):
        if s.tap(text=w,wait=.6,w=1): break
    a=s.snap()
    for t,v in a.items():
        if not v["deleted"]: s.flag("delete","left alive",(t))
    s.look(a,"after deleting",form=False); s.notcheck(a,"after deleting")
    if s.s0[s.key]["event"] and a.get(s.key,{}).get("event") not in(None,"GONE"): s.flag("delete","calendar event left",a[s.key]["event"])
def p_reopen(s,c):
    if c["repeat"]!="none" and c["ends"]!="count1": return
    s.begin({**c,"done":1},prefs={"show_hidden_tasks":True,"show_completed_tasks":True})
    if not s.tick(s.main): s.flag("reopen","cannot reach",""); return
    a=s.snap()
    if a[s.key]["completed"]: s.flag("reopen","still done","")
    for t,f,x,y in diff(s.s0,a):
        if f!="completed": s.flag("reopen",f"changed {f}",(t,x,y))
    s.look(a,"after reopening"); s.notcheck(a,"after reopening")
PROGS={"look":p_look,"list":done("list"),"form":done("form"),"notif":done("notif"),"delete":p_delete,"reopen":p_reopen}
def more():
    try: import run4; PROGS.update(run4.PROGS)
    except ZeroDivisionError: pass
if __name__=="__main__":
    more(); ser,out,ps,rg=sys.argv[1:5]; lo,hi=map(int,rg.split(":")); cs=pairwise(DIMS)
    r=Run(ser); f=open(out,"a"); last=r.d.death_sequence(); t0=time.time(); n=0
    for i in range(lo,min(hi,len(cs))):
        for p in ps.split(","):
            t=time.time(); r.flags=[]; r.res=None; r.i=i
            try: PROGS[p](r,cs[i])
            except Exception as e:
                r.flags.append(("runner",type(e).__name__,traceback.format_exc()[-500:]))
            try:
                for d in r.d.app_deaths(last): last=max(last,d.sequence); r.flags.append(("crash",str(getattr(d,"kind","")),str(d)[:900]))
            except Exception as e: r.flags.append(("runner","deaths",str(e)[:200]))
            f.write(json.dumps(dict(i=i,prog=p,case=cs[i],flags=r.flags,res=r.res,secs=round(time.time()-t,1)),default=str)+"\n"); f.flush(); n+=1
    print(n,"runs",round(time.time()-t0),"s"); r.close()
