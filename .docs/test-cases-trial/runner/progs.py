"""The actions, and after each the general checks. A flag is (rule, what, place, detail)."""
from state import *
ACT="am broadcast -n org.tasks/"
def evsame(x,y):
    """The same event but for a second."""
    return bool(x and y and x!="GONE" and (x[0]==y[0] or not x[0] or x[0]=="(none)") and y!="GONE" and x[3]==y[3] and abs(int(x[1])-int(y[1]))<MIN)
class Run(T):
    def begin(s,c,prefs=None,extra="",notify=False):
        s.seed(c,prefs,extra); s.flags=[]; s.main=TITLES[c["title"]]; s.start()
        if notify: s.notify()
        if c["done"] and not s.row(s.main): s.tap(text="Completed",wait=1,w=.6)
        s.s0=s.snap(); s.key=next(k for k,v in s.s0.items() if v["_id"]==1)
    def flag(s,rule,what,detail): s.flags.append((rule,what,str(detail)[:400]))
    def now_(s): s.k.now=s.now()
    def look(s,st,tag,form=True):
        """Every place that shows the task, against what is stored."""
        s.now_(); k=s.k; rows=s.list(); m=st.get(s.key)
        byid={v["_id"]:v for v in st.values()}
        for v in st.values():
            r=[x for x in rows if x["title"][:11]==(v["title"] or "")[:11]]
            gone=v["deleted"] or v["completed"] or v["hideUntil"]>k.now
            if gone and not v["completed"] and not v["deleted"] and v["parent"]==0: pass
            p=byid.get(v["parent"])
            if (v["deleted"]) and r: s.flag(tag,"list shows deleted",v["title"])
            if not v["deleted"] and not v["completed"] and len(r)!=1 and v["hideUntil"]<=k.now and not p: s.flag(tag,f"list shows it {len(r)} times",v["title"])
            if p and not v["deleted"] and not v["completed"] and not p["deleted"] and not p["completed"] and v["hideUntil"]<=k.now and p["hideUntil"]<=k.now and not p["parent"] and len(r)!=1: s.flag(tag,f"list shows subtask {len(r)} times",v["title"])
            for x in r:
                txt=(x["due"] or ""); 
                if v["dueDate"]:
                    full=txt if txt else ""
                    if not full and not p and not v["completed"]:
                        d=(k.d(v["dueDate"]).date()-k.d(k.now).date()).days; h=(x["head"] or "").lower()
                        ok={0:"today",1:"tomorrow",-1:"yesterday"}.get(d)
                        if h and "due" not in h and "overdue" not in h: ok=None
                        e=None if ok and ok in h else ("no date" if not re.search(r"(mon|tues|wednes|thurs|fri|satur|sun)day|[a-z]{3,9} \d",h) else says(h,v["dueDate"]-(v["dueDate"]%MIN),k))
                        if timed(v["dueDate"]) or e: s.flag(tag,"list has no due text",(v["title"],x["head"],k.d(v["dueDate"])))
                    if full:
                        e=says(full,v["dueDate"],k)
                        if e: s.flag(tag,"list due text",e)
                    h=(x["head"] or "").lower(); d=(k.d(v["dueDate"]).date()-k.d(k.now).date()).days
                    if not p and h and "due" in h:
                        late=d<0 or (timed(v["dueDate"]) and v["dueDate"]<k.now)
                        if ("overdue" in h)!=late and not("today" in h and d==0): s.flag(tag,"list group",(h,k.d(v["dueDate"])))
                elif x["due"]: s.flag(tag,"list shows a due date, none stored",x["due"])
                if sorted(t for t in x["chips"] if t.startswith("tag"))!=v["tags"]: s.flag(tag,"list tags",(x["chips"],v["tags"]))
                kids=[w for w in st.values() if w["parent"]==v["_id"] and not w["deleted"]]
                if bool(v["place"])!=("Home" in x["chips"]): s.flag(tag,"list place",x["chips"])
                x["box"] and None
        if form and m and not m["deleted"] and s.row(s.main,rows):
            if not s.open(s.main): s.flag(tag,"task does not open",""); return
            s.formcheck(st,tag); s.leave()
    def formcheck(s,st,tag):
        k=s.k; ns=s.nodes(); f=s.form(ns) or []; m=st[s.key]; j=" | ".join(f)
        if (m["title"] or "") and m["title"] not in f: s.flag(tag,"form title",f[:4])
        dn=s.find(ns,id="due_date_row"); kids=[]
        if dn: kids=[s.label(n) for n in ns if s.label(n) and dn.bounds.top<=n.bounds.top<dn.bounds.bottom]
        dt_=kids[0] if kids else ""
        if m["dueDate"]:
            e=says(dt_,m["dueDate"],k); 
            if e or dt_.lower().startswith("no "): s.flag(tag,"form due text",e or dt_)
        elif dt_ and not dt_.lower().startswith("no "): s.flag(tag,"form due text, none stored",dt_)
        if s.prio(ns)!=[3-m["importance"]]: s.flag(tag,"form priority",(s.prio(ns),m["importance"]))
        rep=next((x for x in f if x.startswith("Repeats ") and x!="Repeats from" and "\n" not in x),None)
        if bool(m["recurrence"])!=bool(rep): s.flag(tag,"form repeat row",(rep,m["recurrence"]))
        if rep and m["recurrence"]:
            p=split(m["recurrence"]); lo=rep.lower(); n=int(p.get("INTERVAL","1")); unit={"DAILY":("daily","day"),"WEEKLY":("weekly","week"),"MONTHLY":("monthly","month"),"YEARLY":("yearly","year"),"HOURLY":("hourly","hour"),"MINUTELY":("minutely","minute")}[p["FREQ"]]
            if not any(u in lo for u in unit) or (n>1 and str(n) not in lo): s.flag(tag,"form repeat text",(rep,m["recurrence"]))
            if p.get("COUNT") and not(p["COUNT"] in lo or (p["COUNT"]=="1" and "once" in lo)): s.flag(tag,"form repeat count",(rep,m["recurrence"]))
            if p.get("UNTIL"):
                u=p["UNTIL"]; d=dt.date(int(u[:4]),int(u[4:6]),int(u[6:8]))
                if f"{d:%b} {d.day}".lower() not in lo and f"{d:%B} {d.day}".lower() not in lo: s.flag(tag,"form repeat end",(rep,u))
            if p["FREQ"]=="WEEKLY" and p.get("BYDAY"):
                for w in p["BYDAY"].split(","):
                    if {"MO":"mon","TU":"tue","WE":"wed","TH":"thu","FR":"fri","SA":"sat","SU":"sun"}[w] not in lo: s.flag(tag,"form repeat days",(rep,u if 0 else p["BYDAY"]))
            fr="completion date" in j
            if fr!=bool(m["repeat_from"]): s.flag(tag,"form repeats from",(j[:200],m["repeat_from"]))
        for t in m["tags"]:
            if t not in f: s.flag(tag,"form tags",(t,f))
        if bool(m["place"])!=("Home" in f): s.flag(tag,"form place",m["place"])
        if (m["event"] not in(None,"GONE"))!=("Open Calendar Event" in f): s.flag(tag,"form calendar row",m["event"])
        for v in st.values():
            if v["parent"]==m["_id"] and not v["deleted"] and v["title"] and v["title"] not in f: s.flag(tag,"form lacks subtask",v["title"])
        nal=sum(1 for n in ns if s.label(n)=="Delete")-(1 if m["event"] not in(None,"GONE") else 0)
        if nal!=len(m["alarms"])+m["files"]: s.flag(tag,"form reminders",(nal,m["alarms"]))
        est=re.search(r"Est\. ([\d:]+)",j)
        if bool(m["estimatedSeconds"])!=bool(est): s.flag(tag,"form estimate",m["estimatedSeconds"])
        # calendar event against the task
        s.eventcheck(m,tag)
    def eventcheck(s,m,tag):
        e=m["event"]
        if e in(None,"GONE") or not m["dueDate"]: return
        t=int(e[1]); 
        if e[3]=="1":
            if timed(m["dueDate"]): s.flag(tag,"event is all-day, task has a time",e)
            if dt.datetime.fromtimestamp(t/1000,dt.timezone.utc).date()!=s.k.d(m["dueDate"]).date(): s.flag(tag,"event day",(e,s.k.d(m["dueDate"])))
        else:
            if not timed(m["dueDate"]): s.flag(tag,"event has a time, task has none",e)
            if min(abs(m["dueDate"]-t),abs(m["dueDate"]-(int(e[2]) if e[2].isdigit() else 0)))>=MIN: s.flag(tag,"event time",(e,s.k.d(m["dueDate"])))
    def notcheck(s,st,tag,wait=True):
        """A reminder that is due shows; one of a done, deleted or postponed task does not."""
        s.notify(); s.now_(); have=[t for t,_ in s.nots()]
        for v in st.values():
            t=v["title"] or ""; n=sum(1 for h in have if h[:11]==t[:11]) if t else None
            if n is None: continue
            if (v["completed"] or v["deleted"]) and n: s.flag(tag,"notification of a done or deleted task",t)
            if n>1: s.flag(tag,"notified twice",t)
            if any(a[0]==4 and a[1]>s.k.now+MIN for a in v["alarms"]) and n: s.flag(tag,"notification while snoozed",t)
        m=st.get(s.key); i=m and m["_id"]
        if m and have and any(h[:11]==(m["title"] or "?")[:11] for h in have):
            o=s.sh("dumpsys notification --noredact | grep 'NotificationRecord.*pkg=org.tasks'"); r=next((l for l in o.splitlines() if f" id={i} " in l),None)
            if r and ("INSISTENT" in r)!=(m["notificationFlags"]==8): s.flag(tag,"rings on or not, against the setting",(m["notificationFlags"],r[-200:]))
        return have
    def leave(s):
        for _ in range(4):
            ns=s.nodes()
            if s.find(ns,id="fab"): return
            n=s.find(ns,has="Discard") 
            if n: s.tapn(n); continue
            s.back()
    def same(s,a,b,rule,what,skip=()):
        d=[x for x in diff(a,b,skip) if not(x[1]=="event" and evsame(x[2],x[3]))]
        for t,f,x,y in d: s.flag(rule,f"{what}: {f}",(t,x,y))
        return d
    # ---- doors to completion
    def tick(s,title,w=1.0):
        r=s.row(title)
        if not r or not r["box"]: return False
        s.tapn(r["box"],w); return True
    def complete(s,door):
        if door=="list": return s.tick(s.main)
        if door=="notif":
            if not s.sql("select 1 from notification where task=1"): s.sql(f"insert into notification(task,timestamp,type) values(1,{s.now()},2)",False)
            s.sh(ACT+"org.tasks.receivers.CompleteTaskReceiver --el id 1"); time.sleep(1.2); return True
        if door=="form":
            if not s.open(s.main): return False
            b=next(n for n in s.nodes() if (n.class_name or"").endswith("Button") and n.bounds.left<60); s.tapn(b); s.save(); return True
    def aftercomplete(s,b,a,tag):
        """What completing may change, worked out apart from the app."""
        m,n=b[s.key],a.get(s.key); k=s.k
        if not n: s.flag(tag,"task gone",""); return
        nxt=next_due({**m},k.now,k) if m["recurrence"] else None
        if nxt is None:
            if not n["completed"]: s.flag(tag,"still open, should be done"+(" (repeat has ended)" if m["recurrence"] else ""),(m["recurrence"],m["repeat_from"],k.d(m["dueDate"]),k.d(n["dueDate"])))
            kidsdone=True
            allow={"completed","timerStart","elapsedSeconds","alarms"}
            for t,f,x,y in diff(b,a):
                if f=="event" and (evsame(x,y) or (x!="GONE" and y and y!="GONE" and y[0].startswith(x[0]) and abs(int(x[1])-int(y[1]))<MIN)): continue
                if f not in allow: s.flag(tag,f"completing changed {f}",(t,x,y))
        else:
            if n["completed"]: s.flag(tag,"done, should have moved on",(m["recurrence"],m["repeat_from"],nxt))
            else:
                g=k.d(n["dueDate"]); w=nxt
                if g.date()!=w.date() or (timed(m["dueDate"] or (MIN if 0 else 0)) and (g.hour,g.minute)!=(w.hour,w.minute)): s.flag(tag,"next date",(m["recurrence"],"from completion" if m["repeat_from"] else "from due",str(k.d(m["dueDate"])) if m["dueDate"] else "no due",f"got {g}",f"expected {w}"))
                if m["dueDate"] and timed(m["dueDate"])!=timed(n["dueDate"]) and "LY;INTERVAL=" not in str(m["recurrence"]) and not re.search("HOURLY|MINUTELY",m["recurrence"]): s.flag(tag,"next date gained or lost its time",(k.d(m["dueDate"]),g))
                p,q=split(m["recurrence"]),split(n["recurrence"] or "X=1")
                if p.get("COUNT") and q.get("COUNT")!=str(int(p["COUNT"])-1): s.flag(tag,"count",(m["recurrence"],n["recurrence"]))
                if {x:y for x,y in p.items() if x!="COUNT"}!={x:y for x,y in q.items() if x!="COUNT"}: s.flag(tag,"repeat rule changed",(m["recurrence"],n["recurrence"]))
                if m["hideUntil"] and m["dueDate"]:
                    dd=lambda v:(k.d(v["dueDate"]).date()-k.d(v["hideUntil"]).date()).days
                    if dd(m)!=dd(n) or timed(m["hideUntil"])!=timed(n["hideUntil"]): s.flag(tag,"start did not move with due",(k.d(m["hideUntil"]),k.d(m["dueDate"]),k.d(n["hideUntil"]),g))
                if m["hideUntil"] and not n["hideUntil"]: s.flag(tag,"start lost",k.d(m["hideUntil"]))
                if any(x[0]==4 for x in n["alarms"]): s.flag(tag,"old snooze kept",n["alarms"])
                r=lambda v:[x for x in v["alarms"] if x[0] not in(0,4)]
                if r(m)!=r(n): s.flag(tag,"reminders changed",(m["alarms"],n["alarms"]))
                if m["dueDate"]:
                    sh=n["dueDate"]-m["dueDate"]
                    for x,y in zip([x for x in m["alarms"] if x[0]==0],[x for x in n["alarms"] if x[0]==0]):
                        if abs(y[1]-x[1]-sh)>2*HOUR: s.flag(tag,"fixed reminder did not move with due",(k.d(x[1]),k.d(y[1]),sh/DAY))
                for f in("title","importance","notes","estimatedSeconds","notificationFlags","repeat_from","tags","place","list","parent","files","collapsed"):
                    if m[f]!=n[f]: s.flag(tag,f"completing changed {f}",(m[f],n[f]))
                if n["timerStart"]: s.flag(tag,"timer still runs","")
                s.eventcheck(n,tag)
                for t,v in a.items():
                    if t!=s.key and v["completed"]: s.flag(tag,"subtask still done in the next one",t)
        for t,v in a.items():
            if nxt is None and n["completed"] and t!=s.key and not v["completed"]: s.flag(tag,"subtask left open under a done task",(t,v["recurrence"]))
