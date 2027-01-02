"""More actions: each edit, each way out, something else acting while the form is open, two in a row."""
from progs import *
HID={"show_hidden_tasks":True,"show_completed_tasks":True}
def sheet(s,pick,**row):
    if not s.tap(w=.9,wait=1.5,**row): return False
    for p in pick: 
        if not s.tap(text=p,w=.45,wait=1.5) and not s.tap(has=p,w=.45,wait=.5): s.back(); return False
    s.tap(text="OK",w=.8,wait=.4); return True
def rowtext(s,i):
    """The text in the i-th row under the title: 0 start, 1 due, 2 repeat."""
    ns=s.nodes(); d=s.find(ns,id="due_date_row"); 
    if not d: return None
    def inside(t,b): return [s.label(n) for n in ns if s.label(n) and t<=n.bounds.top<b]
    if i==1: return (inside(d.bounds.top,d.bounds.bottom) or [None])[0]
    if i==0: return (inside(d.bounds.top-160,d.bounds.top-5) or [None])[-1]
    return (inside(d.bounds.bottom,d.bounds.bottom+160) or [None])[0]
def typed(s,t): s.sh(f"input text {t}"); time.sleep(.5)
def e_title(s): s.tap(id="task_title"); s.sh("input keyevent 123"); typed(s,"Zz"); return True
def due(*p): return lambda s: sheet(s,p,id="due_date_row")
def start(*p): return lambda s: sheet(s,p,text=rowtext(s,0))
def rep(p):
    def f(s):
        if not s.tap(text=rowtext(s,2),w=.8): return False
        return s.tap(text=p,w=.6,wait=1.5)
    return f
def e_from(s):
    for a,b in(("due date","completion date"),("completion date","due date")):
        n=s.find(s.nodes(),text=a)
        if n: s.tapn(n,.7); return s.tap(text=b,w=.6,wait=1.5) or s.tap(has=b,w=.6,wait=.5)
    return False
def e_prio(i):
    def f(s): r=[n for n in s.nodes() if (n.class_name or"").endswith("RadioButton")]; s.tapn(r[i]); return True
    return f
def e_rand(s): return sheet(s,["Randomly"],text="Add reminder")
def e_delrem(s): return s.tap(text="Delete",wait=.6) if s.s0[s.key]["alarms"] and sum(s.label(n)=="Delete" for n in s.nodes())==1 else (s.tapn(next(n for n in s.nodes() if s.label(n)=="Delete")) or True) if s.s0[s.key]["alarms"] else False
def e_ring(s):
    for a in("Ring once","Ring five times","Ring nonstop"):
        if s.find(s.nodes(),text=a): s.tap(text=a,w=.7); return s.tap(text="Ring nonstop" if a!="Ring nonstop" else "Ring once",w=.6)
def e_list(s): return s.tap(text="Default list",w=.9) and s.tap(text="Second",w=.9)
def e_tag(s):
    t=s.s0[s.key]["tags"]; n="tag3" if "tag3" not in t else None
    if not n or not s.tap(text=t[0] if t else "Add tags",w=1): return False
    ok=s.tap(text=n,w=.5); s.back(); return ok
def e_untag(s):
    t=s.s0[s.key]["tags"]
    if not t or not s.tap(text=t[0],w=1): return False
    ok=s.tap(text=t[0],w=.5); s.back(); return ok
def e_notes(s):
    n=s.s0[s.key]["notes"]; x=s.find(s.nodes(),text="Description") or (s.find(s.nodes(),has=n[:6]) if n else None)
    if not x: return False
    s.tapn(x); s.sh("input keyevent 123"); typed(s,"Nn"); return True
def e_sub(s): return s.tap(text="Add subtask",w=.8) and (typed(s,"Newkid") or True)
def e_delcal(s):
    if s.s0[s.key]["event"] in(None,"GONE"): return False
    ns=s.nodes(); o=s.find(ns,text="Open Calendar Event"); d=[n for n in ns if s.label(n)=="Delete" and abs(n.bounds.top-o.bounds.top)<80]
    if not d: return False
    s.tapn(d[0]); return True
def e_addcal(s): return s.tap(text="Don't add to calendar",w=.9,wait=.6) and s.tap(text="Cal",w=.8)
def e_place(s): return s.tap(text="Add location",w=1.5,wait=.6) and s.tap(text="Home",w=1)
def e_start_timer(s):
    return False
D={"dueDate"}; H={"hideUntil"}; AL={"alarms"}; EV={"event"}
EDITS={"due none":(due("No date"),D|H|AL|EV),"title":(e_title,{"title"}|EV),"due today":(due("Today"),D|H|AL|EV),"due tomorrow":(due("Tomorrow"),D|H|AL|EV),"due 9 AM":(due("9\u202fAM"),D|H|AL|EV),"due no time":(due("No time"),D|H|AL|EV),
 "start =due":(start("Due date"),H|AL),"start =due time":(start("Due time"),H|AL),"start day before":(start("Day before due"),H|AL),"start week before":(start("Week before due"),H|AL),"start none":(start("No date"),H|AL),
 "repeat day":(rep("Every day"),{"recurrence"}|D|EV|H|AL),"repeat week":(rep("Every week"),{"recurrence"}|D|EV|H|AL),"repeat month":(rep("Every month"),{"recurrence"}|D|EV|H|AL),"repeat off":(rep("Does not repeat"),{"recurrence","repeat_from"}),
 "repeat from":(e_from,{"repeat_from"}),"prio 0":(e_prio(0),{"importance"}),"prio 2":(e_prio(2),{"importance"}),"reminder random":(e_rand,AL),"reminder off":(e_delrem,AL),"ring":(e_ring,{"notificationFlags"}),"list":(e_list,{"list"}),
 "tag":(e_tag,{"tags"}),"untag":(e_untag,{"tags"}),"notes":(e_notes,{"notes"}|EV),"subtask":(e_sub,{"+new","notes"}),"no event":(e_delcal,EV),"event":(e_addcal,EV),"place":(e_place,{"place"})}
NAMES=list(EDITS)
def quiet(f): return [x for x in f or [] if x not in("Dismiss","Settings","Cal","Open Calendar Event") and "much information" not in x and "customize this" not in x and not re.match(r"Est\.|Elapsed",x)]
def do_edit(s,c,name,prefs=HID):
    s.begin(c,prefs=prefs)
    if not s.open(s.main): s.flag("edit","cannot open",""); return None
    f0=quiet(s.form())
    if not EDITS[name][0](s): s.res="n/a"; return None
    time.sleep(.3); s.hide() ; f1=quiet(s.form()); s.res=name
    if not s.form(): s.flag("edit","left the form by "+name,s.texts()[:12]); return None
    return f0,f1
def saved(s,c,name,f0,f1,tag):
    a=s.snap(); ok=EDITS[name][1]; d=diff(s.s0,a)
    kids_ok={"list"}
    for t,f,x,y in d:
        if f=="event" and evsame(x,y): continue
        if f not in ok or (t!=s.key and t in s.s0 and f not in kids_ok and not(f=="parent")): s.flag(tag,f"{f} changed too",(name,t,x,y))
    if f0!=f1 and not d: s.flag(tag,"the change was not stored",(name,[x for x in f1 if x not in f0][:5]))
    if name=="title": s.main=a[next(k for k,v in a.items() if v["_id"]==1)]["title"]
    s.key=next(k for k,v in a.items() if v["_id"]==1)
    if s.open(s.main):
        f2=quiet(s.form()); 
        if f2!=f1: s.flag(tag,"form reads otherwise after saving",(name,"before:",[x for x in f1 if x not in f2][:6],"after:",[x for x in f2 if x not in f1][:6]))
        s.formcheck(a,tag+", form"); s.leave()
    s.look(a,tag,form=False); return a
def nth(c_i,j): return NAMES[(c_i*5+j*13)%len(NAMES)]
def p_edit(j):
    def p(s,c):
        n=nth(s.i,j); r=do_edit(s,c,n)
        if not r: return
        s.save(); a=saved(s,c,n,*r,"edit "+n); s.notcheck(a,"edit "+n)
    return p
def p_discard(s,c):
    n=nth(s.i,3); r=do_edit(s,c,n)
    if not r: return
    for _ in range(3):
        s.back()
        if s.tap(has="Discard",wait=.5,w=.8) or s.find(s.nodes(),id="fab"): break
    s.same(s.s0,s.snap(),"discard "+n,"stored all the same")
def p_backsaves(s,c):
    n=nth(s.i,4); r=do_edit(s,c,n,{**HID,"back_button_saves_task":True})
    if not r: return
    for _ in range(3):
        s.back(1)
        if s.find(s.nodes(),id="fab"): break
    saved(s,c,n,*r,"back saves "+n)
def p_rotate(s,c):
    n=nth(s.i,5); r=do_edit(s,c,n)
    if not r: return
    s.sh("cmd window user-rotation lock 1"); time.sleep(1.5); s.sh("cmd window user-rotation lock 0"); time.sleep(1.5); s.hide(); f=quiet(s.form())
    if f!=r[1]: s.flag("rotate","the form lost something",(n,[x for x in r[1] if x not in f][:6],[x for x in f if x not in r[1]][:6]))
    if not s.form(): return
    s.save(); saved(s,c,n,r[0],r[1],"rotate "+n)
def p_kill(s,c):
    n=nth(s.i,6); r=do_edit(s,c,n)
    if not r: return
    s.sh("input keyevent 3"); time.sleep(1); s.sh("am kill org.tasks"); time.sleep(.6); s.sh("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n org.tasks/com.todoroo.astrid.activity.TaskListActivity"); time.sleep(1.5); s.hide(); f=quiet(s.form())
    if not f: s.flag("killed behind","form and its change are gone",(n,)); return
    if f!=r[1]: s.flag("killed behind","the form lost something",(n,[x for x in r[1] if x not in f][:6],[x for x in f if x not in r[1]][:6]))
    s.save(); saved(s,c,n,r[0],r[1],"killed behind "+n)
def p_stale(s,c):
    """Something else changes the task while its form is open with a change."""
    if c["done"]: return
    n=nth(s.i,7); r=do_edit(s,c,n)
    if not r: n="nothing"
    if not s.form(): return
    s.res="stale "+n; s.complete("notif"); b=s.snap()
    if s.form(): s.save()
    a=s.snap(); ch={(t,f):(x,y) for t,f,x,y in diff(s.s0,b)}
    own=EDITS[n][1] if r else set()
    for (t,f),(x,y) in ch.items():
        if f in own or f in("elapsedSeconds",): continue
        k=next((k for k,v in a.items() if t in s.s0 and v["_id"]==s.s0[t]["_id"]),None)
        if k and a[k][f]!=y and not(f=="event" and evsame(a[k][f],y)): s.flag("completed outside, then form saved",f"{f} undone",(n,t,x,y,a[k][f]))
def snooze(s):
    s.sh("am start -n org.tasks/.reminders.SnoozeActivity --el id 1"); return s.tap(has="For an hour",w=1.2,wait=4)
def p_snooze(s,c):
    if c["done"]: return
    s.begin(c,prefs=HID,notify=True)
    if not snooze(s): s.flag("snooze","cannot",s.texts()[:5]); return
    a=s.snap(); z=[x for x in a[s.key]["alarms"] if x[0]==4]
    if len(z)!=1: s.flag("snooze",f"{len(z)} snoozes stored",a[s.key]["alarms"])
    for t,f,x,y in diff(s.s0,a):
        if f!="alarms": s.flag("snooze",f"changed {f}",(t,x,y))
    s.notcheck(a,"snooze"); al=s.alarm()
    if z and (not al or al>z[0][1]+MIN): s.flag("snooze","no alarm for it",(al,z))
    what=["complete","title","due tomorrow","delete","again"][s.i%5]; s.res="snooze, "+what; s.start()
    if what=="again":
        snooze(s); b=s.snap(); z=[x for x in b[s.key]["alarms"] if x[0]==4]
        if len(z)!=1: s.flag("snooze twice",f"{len(z)} snoozes",z)
    elif what=="complete":
        s.tick(s.main); b=s.snap()
        if any(x[0]==4 for x in b.get(s.key,{"alarms":[]})["alarms"]): s.flag("snooze, complete","snooze kept",b[s.key]["alarms"])
        s.notcheck(b,"snooze, complete"); al=s.alarm()
        
    elif what in("title","due tomorrow"):
        if not s.open(s.main) or not EDITS[what][0](s): return
        s.save(); b=s.snap(); k=next(k for k,v in b.items() if v["_id"]==1)
        if what=="title" and a[s.key]["alarms"]!=b[k]["alarms"]: s.flag("snooze, edit the name","reminders changed",(a[s.key]["alarms"],b[k]["alarms"]))
        s.key=k; s.notcheck(b,"snooze, "+what)
    else:
        if not s.open(s.main): return
        s.tap(has="Delete task")
        for w in("OK","Delete"): s.tap(text=w,wait=.5,w=.8)
        s.notcheck(s.snap(),"snooze, delete"); 
def select(s,title):
    r=s.row(title)
    if not r: return False
    b=r["body"].bounds; s.sh(f"input swipe 500 {b.top+30} 500 {b.top+30} 800"); time.sleep(.6); return bool(s.find(s.nodes(),id="edit_tags"))
def menu(s,item):
    n=[n for n in s.nodes() if s.label(n)=="More options" and n.bounds.top<200]; s.tapn(n[0],.7); return s.tap(text=item,w=1.0)
def p_copy(s,c):
    s.begin(c,prefs={**HID,"show_completed_tasks":True})
    if not select(s,s.main): s.flag("copy","cannot select",""); return
    menu(s,"Copy"); 
    for w in("OK","Copy","Yes"): 
        if s.tap(text=w,wait=.5,w=1.2): break
    a=s.snap(); old={v["_id"] for v in s.s0.values()}; new=[v for v in a.values() if v["_id"] not in old]; src=s.s0[s.key]
    for t,f,x,y in diff(s.s0,{k:v for k,v in zip(s.s0,[next((w for w in a.values() if w["_id"]==v["_id"]),None) for v in s.s0.values()]) if v}): s.flag("copy",f"the first one's {f} changed",(t,x,y))
    if len(new)!=len(s.s0): s.flag("copy",f"{len(new)} new of {len(s.s0)}",[v["title"] for v in new]); 
    for v in new:
        o=next((w for w in s.s0.values() if (v["title"] or "")[:11]==(w["title"] or "")[:11]),None)
        if not o: s.flag("copy","unknown title",v["title"]); continue
        for f in("importance","dueDate","hideUntil","notes","estimatedSeconds","notificationFlags","recurrence","repeat_from","tags","place","list","files"):
            if v[f]!=o[f]: s.flag("copy",f"{f} not copied",(o["title"],o[f],v[f]))
        if [x for x in v["alarms"] if x[0]!=4]!=[x for x in o["alarms"] if x[0]!=4]: s.flag("copy","reminders not copied",(o["alarms"],v["alarms"]))
        if v["completed"]: s.flag("copy","the copy is done already",v["title"])
        if o["event"] and v["event"] in(None,"GONE"): s.flag("copy","no event of its own",(o["event"],v["event"]))
        if o["parent"] and not v["parent"]: s.flag("copy","copied subtask lost its parent",v["title"])
def p_multi(s,c):
    """Change one thing of the task and a second one from the multi-select bar."""
    s.begin(c,prefs=HID); w=["tags","priority","move","reschedule","delete"][s.i%5]; s.res=w
    if not select(s,s.main): s.flag("multi","cannot select",""); return
    if w=="tags": s.tap(id="edit_tags",w=1); s.tap(text="tag3"); s.back(1); ok={"tags"}
    elif w=="priority": s.tap(id="edit_priority",w=.8); r=[n for n in s.nodes() if (n.class_name or"").endswith("RadioButton")]; s.tapn(r[0]) if r else 0; s.tap(text="OK",wait=.5,w=1); ok={"importance"}
    elif w=="move": s.tap(id="move_tasks",w=.9); s.tap(text="Second",w=1.2); ok={"list"}
    elif w=="reschedule": s.tap(id="reschedule",w=1); s.tap(text="Tomorrow"); s.tap(text="OK",wait=.5,w=1.2); ok={"dueDate","hideUntil","event","alarms"}
    else: menu(s,"Delete"); s.tap(text="OK",wait=.6,w=1.2); s.tap(text="Delete",wait=.3,w=1); ok={"deleted","-gone"}
    a=s.snap(); d=diff(s.s0,a)
    if not d: s.flag("multi "+w,"nothing changed",""); 
    for t,f,x,y in d:
        if f not in ok and not(f=="parent" and w=="move" and 0): s.flag("multi "+w,f"{f} changed too",(t,x,y))
    if w=="reschedule":
        m,n=s.s0[s.key],a[s.key]
        if m["dueDate"] and timed(m["dueDate"])!=timed(n["dueDate"]): s.flag("multi reschedule","time of day lost or gained",(s.k.d(m["dueDate"]),s.k.d(n["dueDate"])))
    if w=="tags" and a[s.key]["tags"]!=sorted(set(s.s0[s.key]["tags"])^{"tag3"}): s.flag("multi tags","wrong tags",(s.s0[s.key]["tags"],a[s.key]["tags"]))
    if w=="delete" and s.tap(text="Undo",wait=.5,w=1.2): s.same(s.s0,s.snap(),"multi delete, undo","not restored")
    else: s.look(a,"multi "+w)
def p_zone(s,c):
    """The phone moves to another zone; a day stays that day, a moment stays that moment."""
    s.begin(c,prefs=HID); z=["America/Los_Angeles","Europe/London","Asia/Tokyo","Pacific/Kiritimati"][s.i%4]; s.res=z; live=s.i%8<4; h24=s.i%3==0
    if h24: s.sh("settings put system time_12_24 24")
    try:
        if not live: s.stop()
        s.sh("cmd alarm set-timezone "+z); time.sleep(1.5)
        if not live: s.start()
        old=s.k; s.tz=z; s.now_(); s.k=Clock(s.now(),z); a=s.snap()
        for t,f,x,y in diff(s.s0,a): s.flag("zone",f"stored {f} changed",(z,t,x,y))
        for v in a.values():
            if v["dueDate"] and not timed(v["dueDate"]): d=old.d(v["dueDate"]); v["dueDate"]=s.k.ms(dt.datetime(d.year,d.month,d.day,12))
            v["event"]=None if v["event"] is None else v["event"]
        s.look(a,"zone"+(" while open" if live else ""))
    finally: s.sh("settings put system time_12_24 12"); s.tz="America/New_York"; s.sh("cmd alarm set-timezone America/New_York"); time.sleep(.3)
def p_pickers(s,c):
    """Open each panel, agree without a change, save: nothing may change."""
    what=["due","start","repeat","tags","timer","reminder","same repeat"][s.i%7]; s.begin(c,prefs=HID); s.res="picker "+what
    if not s.open(s.main): return
    f0=quiet(s.form())
    if what=="due": ok=sheet(s,[],id="due_date_row")
    elif what=="start": ok=sheet(s,[],text=rowtext(s,0))
    elif what=="repeat": ok=s.tap(text=rowtext(s,2),w=.8) and s.tap(has="Custom",w=1.1) and s.tap(text="OK",w=.9)
    elif what=="same repeat": x=rowtext(s,2); ok=s.tap(text=x,w=.8) and s.tap(text=x,w=.8)
    elif what=="tags": ok=s.tap(text=(s.s0[s.key]["tags"]+["Add tags"])[0],w=1); s.back()
    elif what=="timer": ok=s.tap(has="Est.",w=.9,wait=.5) or s.tap(text="Timer",w=.9,wait=.5); s.tap(text="OK")
    else:
        m=s.s0[s.key]["alarms"]
        if not m: return
        x=next((x for x in s.form() if re.search("before due|When due|When started|Randomly|after due",x)),None); ok=x and s.tap(text=x,w=.9); s.tap(text="OK",wait=.6,w=.8)
        for _ in range(2):
            if not s.form(): s.back()
    f1=quiet(s.form())
    if what=="repeat" and not s.s0[s.key]["recurrence"]: return
    if f1!=f0: s.flag("open "+what+" and agree","form changed",([x for x in f0 if x not in f1][:4],[x for x in f1 if x not in f0][:4]))
    if s.form(): s.save(); s.same(s.s0,s.snap(),"open "+what+" and agree","stored")
def p_seq(s,c):
    """Complete again and again, then take the last one back."""
    if c["done"] or c["repeat"]=="none": return
    s.begin(c,prefs=HID); a=s.s0
    for n in range(3):
        b=a
        if not s.tick(s.main,1.3): s.flag("again",f"cannot tick, round {n+1}",""); return
        a=s.snap(); s.now_(); s.aftercomplete(b,a,f"complete, round {n+1}")
        if a[s.key]["completed"]: break
    if s.tap(text="Undo",wait=1,w=1.2): s.same(b,s.snap(),f"undo, round {n+1}","not restored",("elapsedSeconds","timerStart"))
PROGS={"edit0":p_edit(0),"edit1":p_edit(1),"edit2":p_edit(2),"discard":p_discard,"backsaves":p_backsaves,"rotate":p_rotate,"kill":p_kill,"stale":p_stale,"snooze":p_snooze,"copy":p_copy,"multi":p_multi,"zone":p_zone,"pickers":p_pickers,"seq":p_seq}
