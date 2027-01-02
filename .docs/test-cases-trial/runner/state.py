"""Puts a generated state into Tasks.org and reads back all of it."""
from app import *; from model import *
LIST="3540758100872870891"
class T(App):
    def seed(s,c,prefs=None,extra=""):
        s.names={}; s.reset(prefs); n=s.now(); k=s.k=Clock(n,s.tz); due=k.due(c["due"]); st=k.start(c["start"],due); old=n-10*DAY; q=[]
        lst=s.sql("select cdl_uuid u from caldav_lists limit 1")[0]["u"]; s.lst=lst
        def task(i,title,parent=0,**kw):
            r=dict(_id=i,title=title,importance=3,created=old,modified=old,remoteId=f"t{i}",parent=parent,completed=0); r.update(kw)
            q.append(s.ins("tasks",r)); q.append(s.ins("caldav_tasks",dict(cd_task=i,cd_calendar=lst,cd_remote_id=f"r{i}",cd_object=f"r{i}.ics",cd_remote_parent=f"r{parent}" if parent else None)))
        cal=None
        if c["cal"]=="event" and due:
            a,b=(k.day((k.d(due).date()-k.d(n).date()).days),0)
            if timed(due): a,b=due-1000,due-1000+(5400000 if c["timer"]!="none" else HOUR); z=s.tz
            else:
                d=k.d(due); a=int(dt.datetime(d.year,d.month,d.day,tzinfo=dt.timezone.utc).timestamp()*1000); b=a+DAY; z="UTC"
            s.sh(f"content insert --uri content://com.android.calendar/events --bind calendar_id:i:1 --bind title:s:{shlex.quote(TITLES[c["title"]] or "(none)")} --bind dtstart:l:{a} --bind dtend:l:{b} --bind allDay:i:{int(not timed(due))} --bind eventTimezone:s:{z}")
            m=re.findall(r"_id=(\d+)",s.sh("content query --uri content://com.android.calendar/events --projection _id")); cal=f"content://com.android.calendar/events/{m[-1]}" if m else None
        task(1,TITLES[c["title"]],importance=c["prio"],dueDate=due,hideUntil=st,completed=n-HOUR if c["done"] else 0,recurrence=rule(c,k),repeat_from=c["from"] if c["repeat"]!="none" else 0,
             notificationFlags=c["ring"],calendarUri=cal,notes={"none":None,"short":"some note","lines":"one\ntwo http://x.org\n* three"}[c["notes"]],
             estimatedSeconds=5400 if c["timer"]!="none" else 0,elapsedSeconds=2400 if c["timer"] in("spent","running") else 0,timerStart=n-5*MIN if c["timer"]=="running" else 0)
        su=c["subs"]; d=n-HOUR if c["done"] else 0
        if su!="none":
            task(2,"KidA",1,completed=n-2*HOUR if su=="one_done" else d,dueDate=(due or k.day(0,12))+(2*DAY if su=="dated" else 0) if su in("dated","repeating") else 0,recurrence="FREQ=DAILY" if su=="repeating" else None)
            task(3,"KidB",1,completed=d)
            if su=="nested": task(4,"GrandC",2,completed=d)
        al={"none":[],"default":[(1,0,0,0),(2,0,0,0),(2,DAY,6,DAY)],"before":[(2,-HOUR,0,0),(2,-DAY,0,0)],"fixed_past":[(0,n-2*DAY,0,0)],"fixed_future":[(0,k.day(1,18),0,0)],"snoozed":[(2,0,0,0),(4,n+2*HOUR,0,0)],"start":[(1,0,0,0)],"random":[(3,7*DAY,0,0)]}[c["alarms"]]
        for ty,tm,rp,iv in al: q.append(s.ins("alarms",dict(task=1,type=ty,time=tm,repeat=rp,interval=iv)))
        for i in range(3): q.append(s.ins("tagdata",dict(_id=i+1,remoteId=f"g{i+1}",name=f"tag{i+1}",normalized_name=f"tag{i+1}",tagOrdering="[]",td_order=-1)))
        for i in range(c["tags"]): q.append(s.ins("tags",dict(task=1,name=f"tag{i+1}",tag_uid=f"g{i+1}",task_uid="t1")))
        q.append(s.ins("places",dict(place_id=1,uid="p1",name="Home",latitude=51.5,longitude=.1,place_order=-1,radius=250)))
        if c["place"]!="none": q.append(s.ins("geofences",dict(task=1,place="p1",arrival=1,departure=int(c["place"]=="both"))))
        acc=s.sql("select cda_uuid u from caldav_accounts limit 1")[0]["u"]
        q.append(s.ins("caldav_lists",dict(cdl_id=2,cdl_account=acc,cdl_uuid="L2",cdl_name="Second",cdl_order=-1)))
        s.sql("begin;"+"\n".join(q)+extra+"commit;",False); s.own(); s.c_=c
    def notify(s):
        s.sh("am broadcast -n org.tasks/org.tasks.jobs.NotificationReceiver"); time.sleep(1.6)
    def snap(s):
        """All that is stored, by title, without what always changes."""
        ts=s.sql("select * from tasks"); nm={t["_id"]:f'{t["title"] or "(empty)"}'[:12] for t in ts}; out={}; nm.update({i:n for i,n in s.names.items() if i in nm})
        for t in ts:
            i=t["_id"]; key=nm[i] if list(nm.values()).count(nm[i])==1 else f"{nm[i]}#{i}"; s.names.setdefault(i,key)
            v={x:t[x] for x in("title","importance","dueDate","hideUntil","completed","deleted","notes","estimatedSeconds","elapsedSeconds","timerStart","notificationFlags","recurrence","repeat_from","parent","collapsed")}
            v["completed"]=v["completed"]>0; v["deleted"]=v["deleted"]>0; v["timerStart"]=v["timerStart"]>0; v["recurrence"]=norm(v["recurrence"]); v["notes"]=v["notes"] or None; v["title"]="" if v["title"] in(None,"(No title)") else v["title"]
            v["event"]=s.event(t["calendarUri"]); out[key]=v; v["_id"]=i; v["alarms"]=[];v["tags"]=[];v["place"]=[];v["list"]=None;v["files"]=0
        by={v["_id"]:v for v in out.values()}
        for a in s.sql("select * from alarms"): by[a["task"]]["alarms"].append((a["type"],a["time"],a["repeat"],a["interval"]))
        for a in s.sql("select * from tags"): by[a["task"]]["tags"].append(a["name"])
        for a in s.sql("select * from geofences"): by[a["task"]]["place"].append((a["place"],a["arrival"],a["departure"]))
        for a in s.sql("select * from caldav_tasks where cd_deleted=0"): by[a["cd_task"]]["list"]=a["cd_calendar"]
        for a in s.sql("select task,count(*) n from attachment group by task"): by[a["task"]]["files"]=a["n"]
        for v in out.values(): v["alarms"].sort(); v["tags"].sort()
        return out
    def event(s,uri):
        if not uri: return None
        o=s.sh(f"content query --uri content://com.android.calendar/events --projection _id:title:dtstart:dtend:allDay:deleted --where '_id={uri.rsplit('/',1)[-1]}'")
        m=re.search(r"title=(.*), dtstart=(\d+), dtend=(\w+), allDay=(\d), deleted=0",o,re.S); return m.groups() if m else "GONE"
    def nots(s): return sorted((n.title or "",n.text or "") for n in s.d.notifications() if n.package_name==PK)
    def alarm(s):
        o=s.sh(f"dumpsys alarm | grep -A1 'type 0 origWhen.*{PK}'"); m=re.findall(r"origWhen (\d+)[^\n]*org\.tasks\}\s*\n\s*tag=\*walarm\*:org.tasks/.*NotificationReceiver",o); return min(map(int,m)) if m else None
    # ---- the list
    def list(s,ns=None):
        ns=ns or s.nodes(); out=[]; cur=None; hdr=None
        for n in ns:
            r=(n.resource_name or "").rsplit("/",1)[-1]
            if r=="header": hdr=n.text
            if r=="rowBody": cur={"head":hdr,"chips":[],"due":None,"title":"","box":None,"x":n.bounds.left,"y":n.bounds.top,"desc":None,"body":n}; out.append(cur)
            elif cur and r=="title": cur["title"]=n.text or ""
            elif cur and r=="due_date": cur["due"]=n.text
            elif cur and r=="description": cur["desc"]=n.text
            elif cur and r=="completeBox": cur["box"]=n
            elif cur and r in("bottomAppBar","snackbar_text","systemBarScrim","fab"): cur=None
            elif cur and n.bounds.top>=cur["body"].bounds.bottom: cur=None
            elif cur and s.label(n) and (n.class_name or"").endswith("TextView"): cur["chips"].append(n.text)
        return out
    def row(s,title,rows=None):
        for r in rows if rows is not None else s.list():
            if r["title"][:11]==title[:11]: return r
    def open(s,title,w=.9):
        for _ in range(3):
            r=s.row(title)
            if r:
                b=r["body"].bounds; s.xy((b.left+b.right)/2,b.top+30,w)
                for _ in range(8):
                    if s.form(): s.sh("cmd input_method list >/dev/null"); return True
                    time.sleep(.3)
        return False
    def form(s,ns=None):
        ns=ns or s.nodes()
        if not s.find(ns,id="save_task"): return None
        return [s.label(n).replace("\u202f"," ") for n in sorted(ns,key=lambda n:n.bounds.top) if s.label(n) and not(s.label(n).startswith("Modified ") or s.label(n).startswith("Created "))]
    def prio(s,ns):
        r=[n for n in ns if (n.class_name or"").endswith("RadioButton")]; return [i for i,n in enumerate(r) if any(f.name=="CHECKED" for f in n.flags)]
    def hide(s):
        try: s.d.hide_keyboard()
        except Exception: pass
    def save(s,w=1.0):
        r=s.tap(id="save_task",w=w)
        for _ in range(3):
            if not s.form(): return r
            time.sleep(.3); s.tap(id="save_task",w=w,wait=.5)
        return r
    def back(s,w=.7): s.sh("input keyevent 4"); time.sleep(w)
    def snack(s): 
        ns=s.nodes(); n=s.find(ns,id="snackbar_text"); return s.label(n).replace("\u202f"," ") if n else None
def norm(r):
    if not r: return None
    return ";".join(sorted(r.replace("RRULE:","").split(";")))
def diff(a,b,skip=()):
    o=[]
    for t in sorted(set(a)|set(b)):
        if t not in a: o.append((t,"+new","",b[t]["title"])); continue
        if t not in b: o.append((t,"-gone","","")); continue
        for f in a[t]:
            if f!="_id" and f not in skip and a[t][f]!=b[t][f]: o.append((t,f,a[t][f],b[t][f]))
    return o
