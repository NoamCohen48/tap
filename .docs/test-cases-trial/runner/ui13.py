"""13.9.9 has the same things under other names: this gives its nodes the newer names, and nothing else."""
import dataclasses
def rename(ns):
    import dataclasses as D
    ns=[D.replace(n,text="Undo") if n.text=="UNDO" else n for n in ns]
    save=next((n for n in ns if n.content_description=="Save" and (n.class_name or"").endswith("ImageButton")),None)
    R=dataclasses.replace
    if any(n.text=="Custom recurrence" for n in ns): return [R(n,text="OK",content_description=None) if (n.text or n.content_description)=="Save" else n for n in ns]
    if not save or not any((n.resource_name or"").endswith("/title") and (n.class_name or"").endswith("EditText") for n in ns): return ns
    out=[]; rep=next((n for n in ns if (n.resource_name or"").endswith("task_edit_repeat")),None); st=next((n for n in ns if (n.resource_name or"").endswith("task_edit_start_date")),None)
    for n in ns:
        r=(n.resource_name or"").rsplit("/",1)[-1]; c=(n.class_name or"").rsplit(".",1)[-1]
        if n is save: n=R(n,resource_name="save_task")
        elif r=="title" and c=="EditText": n=R(n,resource_name="task_title")
        elif r=="fab": n=R(n,resource_name="form_done")
        elif c=="ImageView" and n.content_description=="Delete": n=R(n,content_description=None)
        elif rep and st and c=="View" and not r and abs(n.bounds.top-st.bounds.bottom)<8 and abs(n.bounds.bottom-rep.bounds.top)<8: n=R(n,resource_name="due_date_row")
        out.append(n)
    return out
