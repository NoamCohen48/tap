"""The timer, the drawer's lists and counts, a subtask's own form, a custom repeat, search, dragging, clearing."""
from run3 import *
def play(s):
    ns=s.nodes(); t=next((n for n in ns if s.label(n)=="Timer" or re.match(r"Est\.|Elapsed",s.label(n))),None)
    if not t: return False
    s.xy(1015,(t.bounds.top+t.bounds.bottom)/2,.8); return True
def p_timer(s,c):
    c={**c,"timer":["none","spent","running","estimate"][s.i%4],"done":0}; s.begin(c,HID); m=s.s0[s.key]; what=["stop","complete","delete","leave"][(s.i//4)%4]; s.res=f"timer {c['timer']}, {what}"
    if not s.open(s.main) or not play(s): return
    if m["timerStart"]:
        s.save(); a=s.snap(); n=a[s.key]; d=n["elapsedSeconds"]-m["elapsedSeconds"]
        if n["timerStart"]: s.flag("timer","stop: still runs","")
        if not 290<=d<=400: s.flag("timer","stop: time spent",(m["elapsedSeconds"],n["elapsedSeconds"],"ran 5 min"))
        return
    time.sleep(1); 
    if what=="leave":
        s.back(); s.tap(has="Discard",wait=.5); a=s.snap(); nt=[x for x in s.nots() if "imer" in x[0]+x[1]]
        if a[s.key]["timerStart"]!=bool(nt): s.flag("timer","notification against the timer",(a[s.key]["timerStart"],nt)); 
        return
    s.save(); a=s.snap(); n=a[s.key]; nt=[x for x in s.nots() if "imer" in x[0]+x[1]]
    if not n["timerStart"]: s.flag("timer","start: not running","")
    if not nt: s.flag("timer","start: no notification","")
    if n["elapsedSeconds"]!=m["elapsedSeconds"]: s.flag("timer","start changed the time spent",(m["elapsedSeconds"],n["elapsedSeconds"]))
    if what=="stop":
        s.open(s.main); play(s); s.save()
    elif what=="complete": s.tick(s.main)
    else: s.open(s.main); s.tap(has="Delete task"); s.tap(text="OK",wait=.6); s.tap(text="Delete",wait=.5)
    time.sleep(2); b=s.snap(); nt=[x for x in s.nots() if "imer" in x[0]+x[1]]
    if nt: s.flag("timer",what+": notification stays",nt)
    if s.key in b and b[s.key]["timerStart"]: s.flag("timer",what+": still runs","")
    if what!="delete" and s.key in b and not (0<=b[s.key]["elapsedSeconds"]-m["elapsedSeconds"]<30) and not (m["recurrence"] and b[s.key]["elapsedSeconds"]<30): s.flag("timer",what+": time spent",(m["elapsedSeconds"],b[s.key]["elapsedSeconds"]))
def drawer(s):
    n=min((n for n in s.nodes() if (n.class_name or"").endswith("ImageButton")),key=lambda n:n.bounds.left); s.tapn(n,2.2)
FIL=["My Tasks","Today","Recently modified","Notifications","tag1","tag2","Home","Default list","Second"]
def p_filters(s,c):
    """The number in the drawer, and what the list then shows."""
    if c["title"]=="empty": c={**c,"title":"plain"}
    s.begin(c,notify=True); f=FIL[s.i%len(FIL)]; s.res="list "+f; drawer(s); ns=s.nodes(); n=s.find(ns,text=f)
    if not n: s.back(); return
    y=(n.bounds.top+n.bounds.bottom)/2; cnt=[int(s.label(x)) for x in ns if s.label(x).isdigit() and x.bounds.top<y<x.bounds.bottom and x.bounds.left>300]; s.tapn(n,2.2)
    st=s.s0; s.now_(); K=s.k; td=K.d(K.now).date(); rows=s.list(); ids={v["_id"]:v for v in st.values()}
    act=lambda v: not v["completed"] and not v["deleted"] and v["hideUntil"]<=K.now
    test={"My Tasks":lambda v:True,"Today":lambda v:v["dueDate"] and K.d(v["dueDate"]).date()<=td,"tag1":lambda v:"tag1" in v["tags"],"tag2":lambda v:"tag2" in v["tags"],"Home":lambda v:bool(v["place"]),"Default list":lambda v:v["list"]!="L2","Second":lambda v:v["list"]=="L2"}.get(f)
    open_=[r for r in rows if not next((v["completed"] for v in st.values() if (v["title"] or "")[:11]==r["title"][:11]),False)]
    if test:
        want={(v["title"] or "")[:11] for v in st.values() if act(v) and test(v)}; have={r["title"][:11] for r in open_}
        miss=want-have; 
        if miss: s.flag("lists","task missing from "+f,(miss,have))
        if f!="Recently modified":
            for x in have-want:
                v=next(v for v in st.values() if (v["title"] or "")[:11]==x); p=ids.get(v["parent"])
                if not p or (p["title"] or "")[:11] not in want: s.flag("lists","does not belong in "+f,x)
    if (cnt or [0])[0]!=len(open_): s.flag("lists","number in the drawer",(f,cnt,[r["title"][:12] for r in open_]))
def p_subform(s,c):
    """A subtask's own form, opened from its parent's form that has a change."""
    if c["subs"]=="none": return
    n=["prio 0","notes","ring","due tomorrow"][s.i%4]; r=do_edit(s,c,n)
    if not r: return
    s.tap(text="KidB",w=1.2); f=s.form()
    if not f or "KidB" not in f[:3]: s.flag("subtask form","does not open",(f or s.texts())[:4]); return
    s.tap(id="task_title"); s.sh("input keyevent 123"); typed(s,"Zz"); s.hide(); s.save(); 
    for _ in range(2):
        if s.form(): s.save()
    time.sleep(.5); a=s.snap(); kid=next(v for v in a.values() if v["_id"]==3); own=EDITS[n][1]
    if not kid["title"].endswith("Zz"): s.flag("subtask form","its change was not stored",kid["title"])
    if kid["parent"]!=1: s.flag("subtask form","lost its parent",kid["parent"])
    if not [1 for t,f,x,y in diff(s.s0,a) if t==s.key and f in own]: s.flag("subtask form","the parent's change is lost",n)
    for t,f_,x,y in diff(s.s0,a):
        if not(t=="KidB" and f_=="title") and f_ not in own: s.flag("subtask form",f"{f_} changed too",(t,x,y))
def p_custom(s,c):
    """Choose a repeat of one's own, and read it back."""
    unit=["day","week","month","year","hour"][s.i%5]; N=[2,1,13,3][s.i%4]; end=["never","count","on"][s.i%3]
    s.begin({**c,"done":0},HID)
    if not s.open(s.main): return
    if not s.tap(text=rowtext(s,2),w=.8) or not s.tap(has="Custom",w=1.1): return
    ns=s.nodes(); ed=[n for n in ns if (n.class_name or"").endswith("EditText")]
    cur=next((x for x in ns if re.fullmatch(r"(minute|hour|day|week|month|year)s?",s.label(x))),None)
    if not cur or not ed: s.res="n/a"; return
    s.tapn(cur,.7); s.tap(has=unit,w=.7); ed=[n for n in s.nodes() if (n.class_name or"").endswith("EditText")]
    s.tapn(ed[0]); s.sh("input keyevent 123 67 67 67 67"); typed(s,str(N)); s.hide()
    if end=="count": s.tap(text="After"); e=[n for n in s.nodes() if (n.class_name or"").endswith("EditText")]; s.tapn(e[-1]); s.sh("input keyevent 123 67 67 67"); typed(s,"4"); s.hide()
    elif end=="on": s.tap(text="On")
    else: s.tap(text="Never")
    shown=[x for x in s.texts()]; s.tap(text="OK",w=1); s.save(); a=s.snap(); r=split(a[s.key]["recurrence"] or "X=1"); s.res=f"custom {N} {unit} {end}"
    if r.get("FREQ")!={"day":"DAILY","week":"WEEKLY","month":"MONTHLY","year":"YEARLY","hour":"HOURLY"}[unit]: s.flag("custom repeat","unit",(s.res,r))
    if int(r.get("INTERVAL","1"))!=N: s.flag("custom repeat","interval",(s.res,r))
    if (end=="count") != (r.get("COUNT")=="4") or (end=="on")!=("UNTIL" in r) : s.flag("custom repeat","end",(s.res,r,shown[-12:]))
    if "UNTIL" in r:
        d=dt.date(int(r["UNTIL"][:4]),int(r["UNTIL"][4:6]),int(r["UNTIL"][6:8]))
        if not any(f"{d:%b} {d.day}" in x for x in shown): s.flag("custom repeat","end day",(s.res,r,[x for x in shown if re.match(r"[A-Z][a-z]{2} \d",x)]))
    for t,f,x,y in diff(s.s0,a):
        if f not in("recurrence","dueDate","hideUntil","event","alarms"): s.flag("custom repeat",f"{f} changed too",(t,x,y))
    s.look(a,"custom repeat"); 
def p_search(s,c):
    s.begin({**c,"done":0},HID); m=s.s0[s.key]; q=[("title",(m["title"] or "").split(" ")[0]),("upper",(m["title"] or "").split(" ")[0].upper()),("notes","note" if m["notes"] and "note" in m["notes"] else ""),("tag","tag1" if "tag1" in m["tags"] else ""),("sub","KidB" if "KidB" in s.s0 else ""),("percent","%")][s.i%6]
    if not q[1]: return
    s.res="search "+q[0]; s.tap(id="menu_search",w=.9); typed(s,shlex.quote(q[1])); time.sleep(.6); have=[r["title"] for r in s.list()]
    if q[0]=="percent":
        if have: s.flag("search","% finds everything",have)
    else:
        t="KidB" if q[0]=="sub" else m["title"]
        if t not in have: s.flag("search","does not find by "+q[0],(q[1],have))
def p_drag(s,c):
    """Put tasks elsewhere by hand; after a restart they are still there."""
    s.begin({**c,"done":0,"subs":"open2" if c["subs"]=="none" else c["subs"]},{**HID,"manual_sort":True,"sort_mode":11,"group_mode":-1,"subtask_mode":11})
    rows=s.list(); 
    if len(rows)<3: return
    k=next((r for r in rows if r["title"]=="KidB"),None); o=next((r for r in rows if r["title"]=="KidA"),None)
    if not k or not o: return
    how=["swap","indent","out"][s.i%3]; s.res="drag "+how; a,b=k["body"].bounds,o["body"].bounds; up=a.top>b.top
    x0=500; y0=a.top+40; x1=x0+(160 if how=="indent" else -160 if how=="out" else 0); y1=(b.top-20 if up else b.bottom+20) if how!="indent" else y0+2
    s.sh(f"input motionevent DOWN {x0} {y0}; sleep 0.8; for i in 1 2 3 4 5 6 7 8; do input motionevent MOVE $(({x0}+({x1}-{x0})*$i/8)) $(({y0}+({int(y1)}-{y0})*$i/8)); done; sleep 0.3; input motionevent UP {x1} {int(y1)}"); time.sleep(1)
    if s.find(s.nodes(),id="edit_tags"): s.back()
    f=lambda:[(r["title"],r["x"]) for r in s.list()]; p=f(); a_=s.snap(); s.stop(); s.start(); q=f()
    if p!=q: s.flag("drag","other order after a restart",(how,p,q))
    for t,ff,x,y in diff(s.s0,a_):
        if ff not in("parent","list","collapsed"): s.flag("drag",f"{ff} changed",(t,x,y))
    if sorted(x for x,_ in p)!=sorted(r["title"] for r in rows): s.flag("drag","a task vanished",(how,p))
    s.res+=" moved" if [x["title"] for x in rows]!=[x for x,_ in p] or [x["x"] for x in rows]!=[x for _,x in p] else " nothing"
def p_clear(s,c):
    """Clear completed takes the completed ones and no others."""
    s.begin(c,HID); ns=s.nodes(); s.tapn([n for n in ns if s.label(n)=="More options" and n.bounds.top>300][0],.8); s.tap(text="Clear completed",w=.9); s.tap(text="OK",wait=.7,w=1.2); s.tap(text="Delete",wait=.3,w=1); a=s.snap()
    for t,v in s.s0.items():
        gone=t not in a or a[t]["deleted"]; par=next((w for w in s.s0.values() if w["_id"]==v["parent"]),None)
        if gone and not v["completed"]: s.flag("clear completed","took an open task",(t,"parent done" if par and par["completed"] else "parent open" if par else ""))
        if not gone and v["completed"] and not par: s.flag("clear completed","left a completed task",(t,v["recurrence"]))
    if diff(s.s0,a) and s.tap(text="Undo",wait=.6,w=1.2): s.same(s.s0,s.snap(),"clear completed, undo","not restored")
PROGS={**PROGS,"timer":p_timer,"filters":p_filters,"subform":p_subform,"custom":p_custom,"search":p_search,"drag":p_drag,"clear":p_clear}
