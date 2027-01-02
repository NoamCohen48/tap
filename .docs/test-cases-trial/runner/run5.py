"""Written after the blind score, for what it showed to be missing: two things at once, twice in a row, other sizes,
other zones, both directions, tasks side by side. Each is stated as a general rule, not as the bug it came from."""
from run4 import *
GR=[2,8,9,3,4,5]
def kept(p):
    """Setting up a new state empties the flags; these programs set up several, so keep them all."""
    def f(s,c):
        o=[]; was=s.flag; s.flag=lambda *a:(o.append((a[0],a[1],str(a[2])[:400])),was(*a))
        try: p(s,c)
        finally: s.flag=was; s.flags=o
    return f
def side(s,c,prefs,n=10):
    """Other tasks next to the generated one, in two lists."""
    s.seed({**c,"title":"plain","done":0,"repeat":"none"},prefs); s.stop(); r=random.Random(7+s.i); ex=[]
    for i in range(n):
        t=10+i; du=s.k.due(r.choice(["none","today","tomorrow_t","overdue3","next40","tomorrow","today_later"])); st=s.k.start(r.choice(["none","past","=due"]),du)
        if st>s.k.now: st=s.k.start("week_before",0)
        ex+=[s.ins("tasks",dict(_id=t,title=f"Side{i}",importance=r.randrange(4),dueDate=du,hideUntil=st,created=s.k.now-r.randrange(1,20)*DAY,modified=s.k.now-r.randrange(1,20)*DAY,completed=s.k.now-HOUR if i%4==3 else 0,remoteId=f"t{t}",parent=0)),s.ins("caldav_tasks",dict(cd_task=t,cd_calendar=r.choice([s.lst,"L2"]),cd_remote_id=f"r{t}",cd_object=f"r{t}.ics"))]
    s.sql("begin;"+"\n".join(ex)+"commit;",False); s.own(); s.flags=[]; s.start(); s.s0=s.snap()
def p_groups(s,c):
    """Every way to group, up and down: two tasks share a header exactly when they share the value."""
    for g in GR:
        for up in(True,False):
            side(s,c,{**HID,"show_completed_tasks":False,"group_mode":g,"group_ascending":up,"sort_mode":1}); k=s.k; td=k.d(k.now).date()
            T={t["title"]:t for t in s.sql("select t.*,c.cd_calendar cal from tasks t join caldav_tasks c on c.cd_task=t._id")}
            day=lambda v:k.d(v).date() if v else None
            key={2:lambda t:"late" if t["dueDate"] and day(t["dueDate"])<td else day(t["dueDate"]),8:lambda t:day(t["hideUntil"]),9:lambda t:t["cal"],3:lambda t:t["importance"],4:lambda t:day(t["modified"]),5:lambda t:day(t["created"])}[g]
            R=[(key(T[r["title"]]),r["head"],r["title"]) for r in s.list() if r["title"] in T and not T[r["title"]]["parent"]]
            for (a,h,t),(b,j,u) in zip(R,R[1:]):
                if (a==b)!=(h==j): s.flag("groups","same header for other values" if a!=b else "other headers for one value",(f"group {g} {'up' if up else 'down'}",t,str(a),h,u,str(b),j))
def p_cleargrouped(s,c):
    """Clear completed in each grouping."""
    for g,inside in[(g,False) for g in GR]+[(9,True),(2,True)]:
        s.res=f"group {g}"; side(s,c,{**HID,"show_completed_tasks":True,"group_mode":g})
        if inside: drawer(s); s.tap(text="Default list",w=2)
        ns=s.nodes(); s.tapn([n for n in ns if s.label(n)=="More options" and n.bounds.top>300][0],.8); s.tap(text="Clear completed",w=.9); s.tap(text="OK",wait=.7,w=1.2); s.tap(text="Delete",wait=.3,w=1); a=s.snap()
        left=[t for t,v in a.items() if v["completed"] and not v["deleted"] and (v["list"]!="L2" or not inside)]
        if left: s.flag("clear while grouped","left completed tasks",(g,"in one list" if inside else "in all tasks",left,s.texts()[:6]))
def p_nextring(s,c):
    """After a repeating task is completed, nothing rings before its next reminder is due."""
    if c["repeat"]=="none" or "LY;INTERVAL=" in c["repeat"]: c={**c,"repeat":"WEEKLY"}
    for al in("random","before","default"):
        s.begin({**c,"done":0,"title":"plain","alarms":al,"due":"tomorrow_t","start":"none","from":0,"ends":"never","subs":"none"},HID,extra="update tasks set lastNotified=(strftime('%s','now')-3600)*1000 where _id=1;"); time.sleep(4)
        if s.nots(): s.flag("next ring","rings before completing",al); continue
        s.tick(s.main,1.3); time.sleep(5); s.now_(); a=s.snap(); m=a[s.key]
        if m["completed"]: continue
        n=[t for t,_ in s.nots() if t[:5]=="Alpha"]; w=s.alarm(); s.res=f"{s.res or ''} {al} {n} {m['dueDate']} {w}"
        if n: s.flag("next ring",f"{al}: rings at once after completing",(n,s.k.d(m["dueDate"])))
        if al=="random" and w and w<s.k.now+DAY: s.flag("next ring","random, once in a week: due within a day",(s.k.d(w)))
def p_twice(s,c):
    """The same door used twice, fast, does it once."""
    if c["repeat"]=="none": c={**c,"repeat":"DAILY"}
    for door in("notif","list"):
        s.begin({**c,"done":0,"title":"plain","ends":"never","start":"none","subs":"none","from":0,"due":"tomorrow_t"},HID); one=next_due(s.s0[s.key],s.k.now,s.k)
        if door=="notif":
            s.sql(f"insert or ignore into notification(task,timestamp,type) values(1,{s.now()},2)",False); x=ACT+"org.tasks.receivers.CompleteTaskReceiver --el id 1"; s.sh(f"{x} & {x} & wait")
        else:
            b=s.row(s.main)["box"].bounds; p=f"{(b.left+b.right)//2} {(b.top+b.bottom)//2}"; s.sh(f"input tap {p} & input tap {p} & wait")
        time.sleep(2); g=s.k.d(s.snap()[s.key]["dueDate"])
        if one and g.date()!=one.date(): s.flag("twice",door+": moved on twice",(c["repeat"],str(s.k.d(s.s0[s.key]["dueDate"])),f"got {g}",f"expected {one}"))
def p_subgone(s,c):
    """Add two subtasks in the form, take the first away, save: the second is there, the first is not."""
    s.begin({**c,"done":0,"title":"plain"},HID)
    if not s.open(s.main): return
    for t in("Onekid","Twokid"): s.tap(text="Add subtask",w=.8); typed(s,t); s.hide()
    ns=s.nodes(); o=s.find(ns,text="Onekid")
    if not o: s.flag("subtask removed","the first is not in the form",s.texts()[:30]); return
    d=[n for n in ns if n.bounds.left>900 and n.bounds.top<(o.bounds.top+o.bounds.bottom)/2<n.bounds.bottom and "CLICKABLE" in [f.name for f in n.flags]]
    if not d: s.res="no button"; return
    s.tapn(min(d,key=lambda n:n.bounds.bottom-n.bounds.top),.8); f=s.form() or []
    if "Onekid" in f or "Twokid" not in f: s.flag("subtask removed","the form shows the wrong one",[x for x in f if "kid" in x])
    s.save(); a=s.snap(); k=sorted(v["title"] for v in a.values() if "kid" in (v["title"] or "") and not v["deleted"])
    if k!=["Twokid"]: s.flag("subtask removed","stored",k)
def p_chips(s,c):
    """In a list that mixes lists, every task on the outer level says which list it is in."""
    for f in("My Tasks","tag1"):
        s.begin({**c,"done":0,"title":"plain","subs":"open2","start":"none"},HID,extra="insert into tags(task,name,tag_uid,task_uid) values(2,'tag1','g1','t2');"); s.s0=s.snap()
        if f!="My Tasks": drawer(s); s.tap(text=f,w=2)
        R=s.list(); x0=min([r["x"] for r in R] or [0])
        for r in R:
            if r["x"]==x0 and not({"Default list","Second"}&set(r["chips"])): s.flag("chips","outer task without its list",(f,r["title"],r["chips"]))
def p_big(s,c):
    """Very long descriptions: open, leave the app, come back, save."""
    for n in(60_000,400_000,2_500_000):
        s.res=f"{n} letters"; s.seed({**c,"done":0,"title":"plain","start":"none"},HID); s.stop()
        q=f"/data/local/tmp/big.sql"; subprocess.run(["adb","-s",s.ser,"shell",f"cat > {q}"],input=f"update tasks set notes='{('word and more '*(n//14))}' where _id=1;",text=True); s.sh(f"sqlite3 {DB} < {q}"); s.own()
        d0=s.d.death_sequence(); s.start()
        ok=s.open(s.main,2)
        if ok: s.sh("input keyevent 3"); time.sleep(2); s.sh("am start -n org.tasks/com.todoroo.astrid.activity.MainActivity"); time.sleep(2)
        if not s.sh("pidof org.tasks").strip() or not ok: s.flag("big",f"{n} letters: "+("does not open" if not ok else "gone after leaving the app"),[str(x)[:300] for x in s.d.app_deaths(d0)][:1])
def p_east(s,c):
    """A repeat of one's own with an end day, chosen in other zones: what is read is what is stored."""
    for z in("Asia/Tokyo","Pacific/Kiritimati","America/Los_Angeles"):
        s.sh("cmd alarm set-timezone "+z); s.tz=z; time.sleep(.5)
        try:
            s.begin({**c,"done":0,"title":"plain","ends":"never","repeat":"WEEKLY"},HID); s.open(s.main)
            if not(s.tap(text=rowtext(s,2),w=.8) and s.tap(has="Custom",w=1.1)): s.res="n/a"; continue
            s.tap(text="On",w=.6); x=next((n for n in s.nodes() if re.search(r"[A-Z][a-z]+ \d",s.label(n)) and "onthly" not in s.label(n)),None)
            if not x: s.res="no day shown"; continue
            old=s.label(x); s.tapn(x,1.2); s.tap(text="OK",w=1); again=s.find(s.nodes(),text=old)
            if not again: s.flag("end day in "+z,"opened and agreed, day changed",(old,[s.label(n) for n in s.nodes() if re.search(r"^[A-Z][a-z]+ \d",s.label(n))]))
            x=again or next(n for n in s.nodes() if re.search(r"[A-Z][a-z]+ \d",s.label(n)) and "onthly" not in s.label(n)); s.tapn(x,1.2); ds=[n for n in s.nodes() if s.label(n)=="20" or re.search(r"\b20\b.*\d{4}|, [A-Z][a-z]+ 20\b",s.label(n))]
            if ds: s.tapn(ds[0],.5); s.tap(text="OK",w=1)
            shown=[s.label(n) for n in s.nodes() if re.search(r"^[A-Z][a-z]+ \d",s.label(n))]; s.tap(text="OK",w=1); s.save(); u=split(s.snap()[s.key]["recurrence"] or "X=1").get("UNTIL"); s.res=(z,shown,u)
            if ds and (not u or u[6:8]!="20"): s.flag("end day in "+z,"another day stored",(shown,u))
            elif ds and not any(re.search(r"\b20\b",t) for t in shown): s.flag("end day in "+z,"another day shown",(shown,u))
        finally: s.tz="America/New_York"; s.sh("cmd alarm set-timezone America/New_York")
def p_sharesel(s,c):
    """Select all, share: each task is in the text once."""
    s.begin({**c,"done":0,"title":"plain","tags":3,"start":"none","place":"none"},HID)
    if not select(s,s.main): return
    menu(s,"Select all"); menu(s,"Share"); time.sleep(1.5); t="\n".join(s.texts()); s.res=t[:200]; s.back()
    n=t.count("Alpha")
    if n!=1: s.flag("share",f"the task is {n} times in the text",t[:300])
def p_link(s,c):
    """A link in the description opens, with each way to show text."""
    for md in(False,True):
        s.begin({**c,"done":0,"title":"plain","notes":"none","start":"none"},{**HID,"markdown":md,"linkify_task_edit":True},extra="update tasks set notes='http://example.org/aaaa' where _id=1;"); s.open(s.main)
        x=s.find(s.nodes(),has="example.org")
        if not x: s.res="no text"; continue
        s.xy(x.bounds.left+90,(x.bounds.top+x.bounds.bottom)/2,2.5); f=s.sh("dumpsys activity activities | grep -m1 topResumedActivity"); s.res=f.strip()[:200]
        if "org.tasks" in f: s.flag("link","stays in the app, markdown "+str(md),f.strip()[:150])
        s.sh("input keyevent 3")
def p_linklist(s,c):
    """In the list, a link opens the link and the text next to it opens the task."""
    for md in(False,True):
        s.begin({**c,"done":0,"title":"plain","notes":"none","start":"none"},{**HID,"markdown":md,"linkify_task_list":True,"show_description":True},extra="update tasks set notes='http://example.org/aaaa then plain words here' where _id=1;")
        x=s.find(s.nodes(),has="example.org")
        if not x: s.res="no text"; continue
        y=(x.bounds.top+x.bounds.bottom)/2; s.xy(x.bounds.left+520,y,1.5)
        if not s.form(): s.flag("link in the list",f"words next to it do not open the task, markdown {md}",s.texts()[:8])
        s.leave(); s.xy(x.bounds.left+90,y,2.5); f=s.sh("dumpsys activity activities | grep -m1 topResumedActivity").strip()
        if "org.tasks" in f: s.flag("link in the list",f"stays in the app, markdown {md}",(f[:120],"task opened" if s.form() else ""))
        s.sh("input keyevent 3")
def p_bundle(s,c):
    """Two notifications, one task done: the other's stays as it was, and makes no new sound."""
    s.begin({**c,"done":0,"title":"plain","subs":"open2","repeat":"none","alarms":"before","due":"overdue3_t","start":"none"},HID,extra="insert into tasks select 50,"+"1;" if 0 else "")
    s.stop(); s.sql("update tasks set parent=0,dueDate="+str(s.k.day(-1,15,0,1))+",title='Other' where _id=3; insert into alarms(task,type,time,repeat,interval) values(3,2,0,0,0);",False); s.own(); s.start(); s.notify(); time.sleep(1.5)
    def f():
        o=s.sh("dumpsys notification --noredact"); return {m[0]:(m[1],m[2]) for m in re.findall(r"NotificationRecord\(0x\w+: pkg=org\.tasks [^\n]*? id=(-?\d+) [^\n]*?groupKey=(\S+)(?:(?!NotificationRecord\().)*?mUpdateTimeMs=(\d+)",o,re.S)}
    a=f(); s.sh(ACT+"org.tasks.receivers.CompleteTaskReceiver --el id 1"); time.sleep(5); b=f(); s.res=(a,b)
    if "3" not in a or "1" not in a: return
    if "3" not in b: s.flag("bundle","the other notification went away",(a,b))
    elif a["3"][0]!=b["3"][0]: s.flag("bundle","the other notification left its group",(a["3"],b["3"]))
PROGS={**PROGS,**{k:kept(v) for k,v in {"groups":p_groups,"cleargrouped":p_cleargrouped,"nextring":p_nextring,"twice":p_twice,"subgone":p_subgone,"chips":p_chips,"big":p_big,"east":p_east,"sharesel":p_sharesel,"link":p_link,"linklist":p_linklist,"bundle":p_bundle}.items()}}
