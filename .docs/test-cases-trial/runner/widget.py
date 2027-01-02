import sys; from run2 import *
from ui import dump
a=T(sys.argv[1]); allt=lambda:[n.content_description or n.text for n in a.d.screen_snapshot(peek=True).nodes if n.text or n.content_description][:30]
def anyt(t,w=1.5):
    end=time.time()+4
    while time.time()<end:
        for n in a.d.screen_snapshot(peek=True).nodes:
            if (n.text or n.content_description or "").lower()==t.lower(): a.tapn(n,w); return True
        time.sleep(.3)
    return False
try:
    a.reset(); a.start()
    a.sh("am start -n org.tasks/.preferences.MainPreferences"); time.sleep(1.5); a.tap(text="Widget settings",w=1.2); a.tap(text="Add widget to home screen",w=2); print(allt())
    for w in("Create","OK","Done","Save","Add"):
        if a.tap(text=w,w=2,wait=.4): print(w,allt()); break
    print(anyt("Add to home screen",2.5),allt()); 
    a.sh("input keyevent 3"); time.sleep(1.5); dump(a); print(a.sh("dumpsys appwidget | grep -A4 '^Widgets:'; dumpsys appwidget | grep -c 'org.tasks.widget'; grep widget /data/data/org.tasks/shared_prefs/*pref*.xml"))
    a.stop(); a.save_base()
finally: a.close()
