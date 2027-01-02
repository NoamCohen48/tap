"""States and what must hold. Written from the form's own inventory; no code of the app is used here."""
import itertools,random,re,datetime as dt
from zoneinfo import ZoneInfo
from dateutil.rrule import rrulestr
MIN=60000; HOUR=60*MIN; DAY=24*HOUR
DIMS={
 "due":["none","today","today_past","today_later","tomorrow","tomorrow_t","overdue3","overdue3_t","next40","yesterday_2359"],
 "start":["none","=due","day_before","week_before","due_time","past","future","future_t"],
 "repeat":["none","DAILY","DAILY;INTERVAL=3","WEEKLY","WEEKLY;BYDAY=MO,WE,FR","WEEKLY;INTERVAL=2;BYDAY=TU","MONTHLY","MONTHLY;BYMONTHDAY=31","MONTHLY;BYDAY=-1FR","MONTHLY;BYDAY=2TU","YEARLY","HOURLY;INTERVAL=6","MINUTELY;INTERVAL=30"],
 "ends":["never","until_far","until_near","count1","count3"],
 "from":[0,1],
 "subs":["none","open2","one_done","nested","dated","repeating"],
 "alarms":["none","default","before","fixed_past","fixed_future","snoozed","start","random"],
 "ring":[0,8,16],
 "prio":[0,1,2,3],
 "tags":[0,1,3],
 "place":["none","arrive","both"],
 "cal":["none","event"],
 "timer":["none","estimate","spent","running"],
 "notes":["none","short","lines"],
 "title":["plain","long","emoji","words","markdown","empty"],
 "done":[0,0,0,1],
}
TITLES={"plain":"Alpha","long":("Alpha "+"longword "*30).strip(),"emoji":"Alpha 🧑‍🚀 שלום é","words":"Alpha tomorrow 5pm !! #x @y","markdown":"Alpha **b** _i_ http://x.org","empty":""}
def pairwise(dims,seed=1,limit=None):
    """Few states in which each two values meet at least once."""
    rnd=random.Random(seed); names=list(dims); dims={k:list(dict.fromkeys(v)) for k,v in dims.items()}
    left={((a,x),(b,y)) for a,b in itertools.combinations(names,2) for x in dims[a] for y in dims[b]}
    out=[]
    while left and (limit is None or len(out)<limit):
        best=None
        for _ in range(40):
            p=rnd.choice(sorted(left,key=str)) if _<5 else None
            c={k:rnd.choice(v) for k,v in dims.items()}
            if p: c[p[0][0]]=p[0][1]; c[p[1][0]]=p[1][1]
            g=sum((((a,c[a]),(b,c[b])) in left) for a,b in itertools.combinations(names,2))
            if best is None or g>best[0]: best=(g,c)
        c=best[1]; out.append(c)
        left-={((a,c[a]),(b,c[b])) for a,b in itertools.combinations(names,2)}
    return out
class Clock:
    def __init__(s,now,tz): s.now=now; s.tz=ZoneInfo(tz)
    def d(s,ms): return dt.datetime.fromtimestamp(ms/1000,s.tz)
    def ms(s,d): return int(d.replace(tzinfo=s.tz).timestamp()*1000) if d.tzinfo is None else int(d.timestamp()*1000)
    def day(s,n=0,h=0,m=0,sec=0):
        b=s.d(s.now).date()+dt.timedelta(days=n); return s.ms(dt.datetime(b.year,b.month,b.day,h,m,sec))
    def due(s,k):
        """A date alone is noon; a time has one second. That is how the app stores them."""
        n=s.d(s.now)
        return {"none":0,"today":s.day(0,12),"today_past":s.day(0,0,5,1) if n.hour<2 else s.day(0,n.hour-1,0,1),"today_later":s.day(0,23,30,1),
          "tomorrow":s.day(1,12),"tomorrow_t":s.day(1,9,0,1),"overdue3":s.day(-3,12),"overdue3_t":s.day(-3,15,30,1),"next40":s.day(40,12),"yesterday_2359":s.day(-1,23,59,1)}[k]
    def start(s,k,due):
        dd=(s.d(due).date()-s.d(s.now).date()).days if due else 0
        if k in("=due","day_before","week_before","due_time") and not due: k="past"
        if k=="due_time" and due%MIN==0: k="=due"
        return {"none":0,"=due":s.day(dd),"day_before":s.day(dd-1),"week_before":s.day(dd-7),"due_time":due,"past":s.day(-5),"future":s.day(2),"future_t":s.day(1,7,15,1)}[k]
def timed(v): return v%MIN>0
def rule(c,k):
    if c["repeat"]=="none": return None
    e={"never":"","until_far":";UNTIL="+k.d(k.day(400)).strftime("%Y%m%d"),"until_near":";UNTIL="+k.d((k.due(c["due"]) or k.now)+DAY).strftime("%Y%m%d"),"count1":";COUNT=1","count3":";COUNT=3"}[c["ends"]]
    r=c["repeat"]
    if r.startswith("MONTHLY;BYDAY"):  # the form only offers the weekday the due date has
        d=k.d(k.due(c["due"]) or k.now); wd=["MO","TU","WE","TH","FR","SA","SU"][d.weekday()]; last=(d+dt.timedelta(days=7)).month!=d.month
        r=f"MONTHLY;BYDAY={-1 if '-1' in r and last else min((d.day-1)//7+1,4) if not last or (d.day-1)//7<4 else -1}{wd}"
    if r=="MONTHLY;BYMONTHDAY=31": r=r if k.d(k.due(c["due"]) or k.now).day==31 else "MONTHLY"
    return "FREQ="+r+e
def split(r):
    p=dict(x.split("=") for x in r.replace("RRULE:","").split(";") if "=" in x); return p
def next_due(t,now,k):
    """(next due or None when it has ended). Worked out with dateutil, apart from the app."""
    p=split(t["recurrence"]); sub=p["FREQ"] in("HOURLY","MINUTELY"); hasT=timed(t["dueDate"])
    if p.get("COUNT")=="1": return None
    base=k.d(t["dueDate"]) if t["dueDate"] and not t["repeat_from"] else k.d(now)
    if t["dueDate"] and t["repeat_from"] and hasT and not sub: b=k.d(t["dueDate"]); base=base.replace(hour=b.hour,minute=b.minute,second=b.second)
    until=p.get("UNTIL"); n=int(p.get("INTERVAL","1"))
    if sub: nxt=k.d(k.ms(base)+n*(HOUR if p["FREQ"]=="HOURLY" else MIN))
    else:
        b=base.replace(tzinfo=None,microsecond=0)
        if p["FREQ"]=="MONTHLY" and "BYDAY" not in p:
            want=int(p.get("BYMONTHDAY",b.day)); y,m=divmod(b.year*12+b.month-1+(0 if want>b.day and "BYMONTHDAY" in p else n),12); m+=1
            last=(dt.date(y+(m==12),m%12+1,1)-dt.timedelta(days=1)).day; nxt=b.replace(year=y,month=m,day=min(want,last))
        else:
            q=";".join(f"{a}={v}" for a,v in p.items() if a not in("UNTIL","COUNT"))
            nxt=rrulestr(q,dtstart=b).after(b)
        nxt=nxt.replace(tzinfo=k.tz)
    if until and nxt.strftime("%Y%m%d")>until[:8]: return None
    return nxt
# ---- what a date text says
MON={m:i+1 for i,m in enumerate("jan feb mar apr may jun jul aug sep oct nov dec".split())}
WD="mon tue wed thu fri sat sun".split()
def says(text,v,k):
    """What in this text disagrees with the value, or None."""
    d=k.d(v); today=k.d(k.now).date(); t=text.replace("\u202f"," ").replace("\u00a0"," ").lower()
    m=re.search(r"\b(\d{1,2})(?::(\d\d))? ?([ap]m)\b",t)
    if m:
        if not timed(v): return f"shows a time ({text!r}) and there is none"
        h=int(m[1])%12+(12 if m[3]=="pm" else 0)
        if (h,int(m[2] or 0))!=(d.hour,d.minute): return f"{text!r} is not {d:%H:%M}"
    elif re.search(r"\b(\d{1,2}):(\d\d)\b",t):
        m=re.search(r"\b(\d{1,2}):(\d\d)\b",t)
        if not timed(v): return f"shows a time ({text!r}) and there is none"
        if (int(m[1]),int(m[2]))!=(d.hour,d.minute): return f"{text!r} is not {d:%H:%M}"
    elif timed(v): return f"{text!r} lacks the time {d:%H:%M}"
    dd=(d.date()-today).days
    for w,x in(("today",0),("tomorrow",1),("yesterday",-1),("tmrw",1)):
        if re.search(rf"\b{w}\b",t) and dd!=x: return f"{text!r} is not {d:%a %b %d}"
    m=re.search(r"\b(mon|tue|wed|thu|fri|sat|sun)[a-z]*\b",t)
    if m and WD.index(m[1])!=d.weekday(): return f"{text!r} is not {d:%a %b %d}"
    m=re.search(r"\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* (\d{1,2})\b",t)
    if m and (MON[m[1]],int(m[2]))!=(d.month,d.day): return f"{text!r} is not {d:%a %b %d}"
    return None
if __name__=="__main__":
    c=pairwise(DIMS); print(len(c)); print(c[0])
