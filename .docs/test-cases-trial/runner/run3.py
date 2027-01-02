"""The widget, the order of a list, new tasks, sharing into the app, and reminders that really come."""
from run2 import *
def w_rows(s):
    s.sh("input keyevent 3"); time.sleep(1.3); out=[]; cur=None
    for n in s.nodes():
        r=(n.resource_name or "").rsplit("/",1)[-1]
        if r=="widget_row" or r=="row": cur=None
        if r.startswith("widget_complete") : cur={"box":n,"title":"","due":None,"other":[]}; out.append(cur)
        elif r=="widget_text": 
            if cur is None or cur["title"]: cur={"box":None,"title":"","due":None,"other":[]}; out.append(cur)
            cur["title"]=n.text or ""
        elif cur and r.startswith("widget_due"): cur["due"]=n.text
        elif cur and n.text and not r.startswith("widget_desc"): cur["other"].append(n.text)
    return out
def w_compare(s,st,tag):
    """The widget against the list: the same tasks with the same dates."""
    w=w_rows(s); s.start(); l=[r for r in s.list()]; s.now_()
    dn={(v["title"] or "")[:9] for v in st.values() if v["completed"]}; a=[y for x in w for y in [(x["title"] or "")[:9]] if y not in dn]; b=[y for x in l for y in [(x["title"] or "")[:9]] if y not in dn]
    if sorted(a)!=sorted(b): s.flag(tag,"widget and list show other tasks",("widget",a,"list",b))
    by={(v["title"] or "")[:9]:v for v in st.values()}
    for x in w:
        v=by.get(x["title"][:9])
        if v and x["due"]:
            e=says(x["due"],v["dueDate"],s.k) if v["dueDate"] else "has a date, none stored"
            if e: s.flag(tag,"widget due text",e)
    return w
WP={"show_hidden_tasks":False}
def p_widget(s,c):
    s.begin(c); w_compare(s,s.s0,"widget"); what=["tick","edit","snooze"][s.i%3]; s.res="widget "+what
    w=w_rows(s); r=next((x for x in w if x["title"][:9]==s.main[:9]),None)
    if not r or not s.main: return
    if what=="tick" and r["box"]:
        s.tapn(r["box"],2); a=s.snap(); 
        if c["done"]: return
        s.aftercomplete(s.s0,a,"complete by widget"); s.res_=diff(s.s0,a); w_compare(s,a,"widget after its own tick")
    else:
        s.start(); n=nth(s.i,2)
        if not s.open(s.main) or not EDITS[n][0](s): return
        s.save(); a=s.snap(); time.sleep(.5); w_compare(s,a,"widget after edit "+n)
# ---- a list of many tasks
MODES={0:"auto",1:"title",2:"due",3:"priority",4:"modified",5:"created",8:"start",9:"list"}
def p_sort(s,c):
    ms=list(MODES); m=ms[s.i%8]; g=[-1,2,3,8,9,4,5][(s.i//2)%7]; up=s.i%3!=0; gu=s.i%5!=0; sm=ms[(s.i+3)%8]
    pr={"sort_mode":m,"group_mode":g,"sort_ascending":up,"group_ascending":gu,"subtask_mode":sm,"subtask_ascending":True,"show_hidden_tasks":True,"show_completed_tasks":s.i%4<2,"completed_tasks_at_bottom":s.i%2==0}
    s.res=f"sort {MODES[m]} {up}, group {g} {gu}, subtasks {MODES[sm]}"
    base={**c,"title":"plain","subs":"open2","done":0}; rnd=random.Random(s.i); s.reset(); k=Clock(s.now(),s.tz); ex=[]
    lst=None; s.seed(base,pr); s.stop(); dues=["none","today","tomorrow_t","overdue3","next40","today_later","overdue3_t","tomorrow"]
    names=["beta","Ärger","zeta","Alpha2","10 x","2 x","émile","Omega","delta","Echo"]
    for i,nme in enumerate(names):
        t=10+i; du=s.k.due(rnd.choice(dues)); 
        ex.append(s.ins("tasks",dict(_id=t,title=nme,importance=rnd.randrange(4),dueDate=du,hideUntil=s.k.start(rnd.choice(["none","past","future","=due"]),du),created=s.k.now-rnd.randrange(1,40)*DAY//3,modified=s.k.now-rnd.randrange(1,40)*DAY//4,completed=s.k.now-DAY*rnd.randrange(1,5) if i%5==4 else 0,remoteId=f"t{t}",parent=0)))
        ex.append(s.ins("caldav_tasks",dict(cd_task=t,cd_calendar=rnd.choice([s.lst,"L2"]),cd_remote_id=f"r{t}",cd_object=f"r{t}.ics")))
    s.sql("begin;"+"\n".join(ex)+"commit;",False); s.own(); s.flags=[]; s.start()
    full={t["_id"]:t for t in s.sql("select t.*,c.cd_calendar cal from tasks t join caldav_tasks c on c.cd_task=t._id")}
    rows=s.list(); byt={t["title"]:t for t in full.values()}; seen=[r["title"] for r in rows]
    for t in full.values():
        want=1 if not t["completed"] or pr["show_completed_tasks"] else 0
        if seen.count(t["title"])!=want and not(t["completed"] and want): s.flag("sort",f"shown {seen.count(t['title'])} times, not {want}",(s.res,t["title"],t["completed"]>0))
    def eff(v): return v+(43140000 if v%MIN==0 else 0) if v else 1<<60
    key={1:lambda t:t["title"].upper(),2:lambda t:eff(t["dueDate"]),3:lambda t:t["importance"],4:lambda t:t["modified"],5:lambda t:t["created"],8:lambda t:(t["hideUntil"]+(86399000 if t["hideUntil"]%MIN==0 else 0)) if t["hideUntil"] else 1<<60}
    for x,y in zip(rows,rows[1:]):
        a,b=byt.get(x["title"]),byt.get(y["title"])
        if not a or not b or x["head"]!=y["head"] or x["x"]!=y["x"] or a["parent"]!=b["parent"] or bool(a["completed"])!=bool(b["completed"]): continue
        if m in key and not a["parent"] and not a["completed"]:
            p,q=key[m](a),key[m](b)
            if (p>q) if up else (p<q): s.flag("sort","wrong order",(s.res,x["title"],y["title"],p,q))
    for r in rows:
        t=byt.get(r["title"]); h=(r["head"] or "").lower()
        if not t or t["parent"] or (t["completed"] and "complet" in h): continue
        if g==3 and h and "priority" in h:
            if ["high","medium","low","no"][t["importance"]] not in h: s.flag("sort","group priority",(h,t["importance"]))
        if g==2 and h:
            late=t["dueDate"] and (s.k.d(t["dueDate"]).date()<s.k.d(s.k.now).date())
            if (not t["dueDate"]) != ("no due" in h or "no date" in h): s.flag("sort","group due",(h,t["title"],t["dueDate"]))
            if late and "overdue" not in h and not t["completed"]: s.flag("sort","group due",(h,t["title"]))
        if g==9 and h and h!={"L2":"second"}.get(t["cal"],"default list"): s.flag("sort","group list",(h,t["cal"]))
# ---- new tasks
URG={"0":None,"1":0,"2":1,"3":2,"4":7}; 
def p_new(s,c):
    """Each default, and each place a new task can be made from."""
    i=s.i; u=str(i%5); h=str([0,1,2,3][(i//2)%4]); p=str(i%4); rc=[None,"FREQ=DAILY","FREQ=WEEKLY;BYDAY=MO","FREQ=MONTHLY"][(i//3)%4]; ring=str([0,16,8][i%3]); cal=i%4==1; via=["list","tag","second list","tag","place","priority"][i%6] if i%2 else "list"
    pr={"p_def_urg":u,"p_def_hide":h,"p_def_imp":p,"rmd_default_reminder_mode":ring,"show_hidden_tasks":True}
    if rc: pr["default_recurrence"]=rc
    if cal: pr["default_calendar_id"]="1"
    b={**{k:"none" for k in DIMS},"from":0,"ring":0,"prio":1,"tags":1,"place":"arrive","title":"plain","done":0,"ends":"never"}
    s.begin(b,pr); s.res=f"due {u} start {h} prio {p} repeat {rc} ring {ring} cal {cal} from {via}"
    if via=="tag": s.tap(text="tag1",w=1)
    if via=="place": s.tap(text="Home",w=1)
    if via=="second list": 
        s.sql("update caldav_tasks set cd_calendar='L2' where cd_task=1",False); s.stop(); s.start(); s.tap(text="Second",w=1)
    s.tap(id="fab",w=1.3)
    if not s.form(): s.flag("new","no form",s.texts()[:8]); return
    s.tap(id="task_title"); typed(s,"Fresh"); s.hide(); f1=[x for x in quiet(s.form()) if x!="Delete task"]; s.save(); time.sleep(.4); a=s.snap(); n=a.get("Fresh")
    if not n: s.flag("new","not stored",s.res); return
    d=URG[u]; s.now_()
    if d is not None:
        if not n["dueDate"] or (s.k.d(n["dueDate"]).date()-s.k.d(s.k.now).date()).days!=d: s.flag("new","default due date",(u,d,n["dueDate"]))
    elif n["dueDate"] and not rc: s.flag("new","a due date nobody set",(s.res,s.k.d(n["dueDate"])))
    if n["importance"]!=int(p): s.flag("new","default priority",(p,n["importance"]))
    if n["notificationFlags"]&24!=int(ring): s.flag("new","default ring",(ring,n["notificationFlags"]))
    if via=="tag" and n["tags"]!=["tag1"]: s.flag("new","tag of the list",n["tags"])
    if via=="place" and not n["place"]: s.flag("new","place of the list","")
    if via=="second list" and n["list"]!="L2": s.flag("new","list of the list",n["list"])
    if cal and n["dueDate"] and not n["event"]: s.flag("new","default calendar: no event",s.res)
    s.key="Fresh"; s.main="Fresh"
    if not s.row("Fresh"): s.flag("new","not in the list it was made from",(s.res,[r["title"] for r in s.list()])); s.stop(); s.start()
    if s.open("Fresh"):
        f2=[x for x in quiet(s.form()) if x!="Delete task"]
        if f1!=f2: s.flag("new","form reads otherwise after saving",(s.res,[x for x in f1 if x not in f2][:6],[x for x in f2 if x not in f1][:6]))
        s.formcheck(a,"new"); s.leave()
TXT=["Buy milk","http://x.org/a?b=1&c=2","Two\nlines","Call tomorrow 5pm","50% off_now","O'Brien \"q\""]
def p_share(s,c):
    b={**{k:"none" for k in DIMS},"from":0,"ring":0,"prio":1,"tags":0,"title":"plain","done":0,"ends":"never"}
    s.begin(b,HID); t=TXT[s.i%6]; sub=s.i%2; twice=s.i%3==0
    cmd="am start -n org.tasks/com.todoroo.astrid.activity.ShareLinkActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "+shlex.quote(t)+(" --es android.intent.extra.SUBJECT Subj" if sub else ""); s.res=("share",t,sub,twice)
    if s.i%4==3: s.open(s.main); e_title(s)
    for _ in range(1+twice): s.sh(cmd); time.sleep(2); 
    f=s.form()
    if not f: s.flag("share","no form",s.texts()[:8]); return
    s.hide(); s.save(); 
    if s.form(): s.save()
    a=s.snap(); new=[v for k,v in a.items() if v["_id"]!=1]; j=" ".join((v["title"] or "")+" "+(v["notes"] or "") for v in new)
    if not new: s.flag("share","nothing stored",s.res)
    if t not in j: s.flag("share","text lost or changed",(s.res,j))
    if sub and "Subj" not in j: s.flag("share","subject lost",(s.res,j))
    if s.i%4==3 and not any(v["title"].endswith("Zz") for v in a.values() if v["_id"]==1): s.flag("share","the open form's change is lost",s.res)
# ---- reminders that come while we wait
def p_fires(s,c):
    """Tasks whose reminder is due in the next two minutes, all kinds at once."""
    b={**{k:"none" for k in DIMS},"from":0,"ring":0,"prio":1,"tags":0,"title":"plain","done":0,"ends":"never"}; quiet_=s.i%4==3
    pr={"show_hidden_tasks":s.i%2==0}
    s.seed(b,pr); s.flags=[]; s.res="quiet hours" if quiet_ else "fires"; n=s.now(); m=n-n%MIN+2*MIN; q=[]; K=s.k
    if quiet_:
        d=K.d(n); ms=(d.hour*60+d.minute)*MIN; x=s.sh(f"cat {PREF}").replace('<boolean name="enable_qhours" value="false" />','<boolean name="enable_qhours" value="true" />').replace("</map>",f'<int name="notif_qstart_new" value="{(ms-30*MIN)%DAY}" /><int name="notif_qend_new" value="{(ms+60*MIN)%DAY}" />\n</map>')
        subprocess.run(["adb","-s",s.ser,"shell",f"cat > {PREF}"],input=x,text=True)
    def t(i,title,al,**kw):
        q.append(s.ins("tasks",{**dict(_id=i,title=title,importance=2,created=n-DAY,modified=n-DAY,remoteId=f"t{i}"),**kw})); q.append(s.ins("caldav_tasks",dict(cd_task=i,cd_calendar=s.lst,cd_remote_id=f"r{i}",cd_object=f"r{i}.ics")))
        for ty,tm,rp,iv in al: q.append(s.ins("alarms",dict(task=i,type=ty,time=tm,repeat=rp,interval=iv)))
    t(10,"WhenDue",[(2,0,0,0)],dueDate=m+1000); t(11,"Before",[(2,-HOUR,0,0)],dueDate=m+HOUR+1000); t(12,"Starts",[(1,0,0,0)],hideUntil=m+1000); t(13,"Fixed",[(0,m,0,0)]); t(14,"Snoozed",[(2,0,0,0),(4,m,0,0)],dueDate=K.day(-1,10,0,1),lastNotified=n-HOUR)
    t(15,"DoneOne",[(2,0,0,0)],dueDate=m+1000,completed=n-MIN); t(16,"Gone",[(2,0,0,0)],dueDate=m+1000,deleted=n-MIN); t(17,"Both",[(1,0,0,0),(2,0,0,0)],dueDate=m+1000,hideUntil=m+1000); t(18,"Later",[(2,0,0,0)],dueDate=m+30*MIN+1000); t(19,"Repeats",[(2,0,3,MIN)],dueDate=m+1000); t(20,"HiddenDue",[(2,0,0,0)],dueDate=m+1000,hideUntil=K.day(1)); t(21,"ReadSnooze",[(2,0,0,0),(4,n+2*HOUR,0,0)],dueDate=m+1000,lastNotified=0)
    s.sql("begin;"+"\n".join(q)+"commit;",False); s.own(); s.start(); time.sleep(2); early=[x for x,_ in s.nots()]
    if early: s.flag("fires","before its time",early)
    if s.i%2: s.sh("input keyevent 3")
    while s.now()<m+6000: time.sleep(1.5)
    time.sleep(2); have=[x for x,_ in s.nots()]; want=["Before","Both","Fixed","HiddenDue","Repeats","Snoozed","Starts","WhenDue"]
    if quiet_: want=[]
    for x in want:
        if have.count(x)!=1: s.flag("fires",f"{x}: {have.count(x)} notifications, not 1",have)
    for x in set(have)-set(want)-{""}: s.flag("fires",f"{x}: notified, should not be",have)
    if quiet_: 
        al=s.alarm(); s.now_()
        if not al or abs(al-(n+60*MIN))>2*MIN: s.flag("fires","no alarm at the end of the quiet hours",(al and K.d(al)))
        return
    if not s.i%2:
        vis=[r["title"] for r in s.list()]
        if "Starts" not in vis: s.flag("fires","started task not in the open list",vis)
        for r in s.list():
            if r["title"]=="WhenDue" and "overdue" not in (r["head"] or "").lower(): s.res="fires; WhenDue under "+str(r["head"])
    e=next((x for x in s.sql("select * from tasks where _id=10")),None)
    while s.now()<m+MIN+8000: time.sleep(2)
    time.sleep(2); r=s.sql("select lastNotified from tasks where _id=19")[0]["lastNotified"]; w=s.sql("select lastNotified from tasks where _id=10")[0]["lastNotified"]
    if r<m+MIN: s.flag("fires","the repeated reminder did not come again",(K.d(r),K.d(m)))
    if w>=m+MIN: s.flag("fires","a single reminder came twice",(K.d(w),K.d(m)))
PROGS={**PROGS,"widget":p_widget,"sort":p_sort,"new":p_new,"share":p_share,"fires":p_fires}
