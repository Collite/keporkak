#!/usr/bin/env python3
"""kp-times: counts and timings of one carried stage, read from the logs only (S4.12 T6, `just times`).
usage: kp-times.py <stage, e.g. KP/P4/S4.14> [from seq, default the stage log's first] [bound in weighted tokens] [seat ...]
Seats named are read from their transcripts for where they sat quiet. The project is $KP_PROJECT (~/Dev/keporkak/project),
the transcripts $KP_TRANSCRIPTS (the office's <roots.seats>/_transcripts). Each seat's `seat.cost` stands beside its tokens:
the agent's own reckoning at list prices, not money spent; a session loaded at a re-seat counts from its load, so the cost of
each session that ended is added to the last of the session that runs."""
import json,sys,os,glob,collections
from datetime import datetime
if len(sys.argv)<2: sys.exit(__doc__)
os.chdir(os.path.expanduser(os.environ.get('KP_PROJECT','~/Dev/keporkak/project')))
stage=sys.argv[1].split('/')
if len(stage)!=3 or not stage[1].startswith('P') or not stage[2].startswith('S'): sys.exit('not a stage: %s — a stage is like KP/P4/S4.14'%sys.argv[1])
stem='%s-%s'%(stage[1].lower(),stage[2].lower()); f='mail/%s/%s.jsonl'%(stage[0],stem)
if not os.path.exists(f): sys.exit('no such log: %s — the stage is like KP/P4/S4.14'%f)
L=lambda p:[json.loads(l) for l in open(p) if l.strip()]
nums=[int(a) for a in sys.argv[2:] if a.isdigit()]; seats=[a for a in sys.argv[2:] if not a.isdigit()]
st=L(f); frm=nums[0] if nums else st[0]['seq']
bound=nums[1] if len(nums)>1 else None
off=[r for p in sorted(glob.glob('mail/_office/*.jsonl')) for r in L(p) if r['seq']>=frm]
T=lambda r:datetime.fromisoformat(r['at'].replace('Z','+00:00'))
try:
    from zoneinfo import ZoneInfo; TZ=ZoneInfo('Europe/Prague')
except Exception: TZ=None
lt=lambda t:t.astimezone(TZ).strftime('%d %H:%M:%S')
loc=lambda r:lt(T(r))
def d(s):
    s=int(s); return '%dh%02dm'%(s//3600,s%3600//60) if s>=3600 else '%dm%02ds'%(s//60,s%60)
H=lambda t:print('\n== '+t)
ev=collections.defaultdict(list)
for r in st+off:
    if 'event' in r and 'id' in r: ev[r['id']].append(r)
msgs=[r for r in st if 'event' not in r]

H('1. The stage, state by state (local time)')
tr=[r for r in st if r.get('event')=='transition' and r.get('machine')=='stage']
dw=collections.Counter()
for a,b in zip(tr,tr[1:]+[None]):
    n=(T(b)-T(a)).total_seconds() if b else None
    if n is not None: dw[a['to']]+=n
    print('%s  %-12s -> %-12s %-8s %s'%(loc(a),a['from'],a['to'],a.get('rule',''),d(n) if n is not None else ''))
if tr:
    print('whole: %s from %s to %s'%(d((T(tr[-1])-T(tr[0])).total_seconds()),tr[0]['from'],tr[-1]['to']))
    print('in each state: '+' · '.join('%s %s'%(k,d(v)) for k,v in dw.most_common()))

H('2. Where it waited on Bora')
tot=0
for m in msgs:
    de=[e for e in ev[m['id']] if e['event']=='delivered']
    if m.get('from')=='bora' or not de: continue
    if 'bora' not in de[0].get('to',[]) or not (de[0].get('ticket') or m.get('to')=='bora'): continue
    ans=[x for x in msgs if x.get('from')=='bora' and (x.get('re')==m['id'] or x.get('thread')==m['id']) and x['seq']>m['seq']]
    w=(T(ans[0])-T(m)).total_seconds() if ans else None
    if w: tot+=w
    print('%s  %-20s %-12s %s -> %s'%(loc(m),m['kind'],m['from'],m['id'],('%s after %s'%(ans[0]['kind'],d(w))) if ans else 'no answer in this log'))
print('all of Bora\'s messages:'); 
for m in msgs:
    if m.get('from')=='bora': print('%s  %-10s re %s  %s'%(loc(m),m['kind'],m.get('re','-'),json.dumps(m.get('args',{}))[:70]))
print('waited on Bora in all: '+d(tot))

H('3. Refusals')
for r in st:
    if r.get('event')=='refused':
        m=next((x for x in msgs if x['id']==r['id']),{})
        print('%s  %-12s %-14s %-8s %s  (the seat\'s %s today)'%(loc(r),m.get('from','?'),m.get('kind','?'),r.get('rule',''),r.get('requirement','')[:90],r.get('refusals_today','?')))

H('4. Messages by kind · stops, pauses, expiries')
print(' · '.join('%s %d'%kv for kv in collections.Counter(m['kind'] for m in msgs).most_common()))
for m in msgs:
    if m['kind'] in ('stop','pause','resume','seat-gone','re-seated','anomaly-stop','stop-triage','ruling-request','status-report','verdict','re-verdict','review-request','fix-report','merge','stage-exit'):
        print('%s  %-16s %-12s %s'%(loc(m),m['kind'],m['from'],m.get('subject','')[:80]))
for r in st:
    if r.get('event')=='expired': print('%s  expired %s %s'%(loc(r),r['id'],r.get('rule','')))

H('5. Operations that took over 5 s, or failed')
open_={}
for r in st+off:
    if r.get('event')!='op': continue
    k=(r['op'],r.get('cause'))
    if r['phase']=='requested': open_[k]=r
    elif k in open_:
        n=(T(r)-T(open_.pop(k))).total_seconds()
        if n>5 or r['phase']!='ok': print('%s  %-20s %-7s %s %s'%(loc(r),r['op'],r['phase'],d(n),r.get('reason','')[:80]))
for k,r in open_.items(): print('%s  %-20s requested, no result logged'%(loc(r),k[0]))

H('6. Tokens, weighted, as the daemon counted (a lower bound)')
per=collections.Counter(); turns=collections.Counter()
for r in st+off:
    if r.get('fact')=='seat.usage' and r['seq']>=frm:
        s=r['subject'].split(',')[0]; per[s]+=r['value']; turns[s]+=1
ended=collections.Counter(); running={}
for r in sorted((r for r in st+off if r.get('fact')=='seat.cost' and r['seq']>=frm),key=lambda r:r['seq']):
    s=r['subject'].split(',')[0]
    if 'the session ended' in (r.get('evidence') or ''): ended[s]+=r['value']; running.pop(s,None)
    else: running[s]=r['value']
usd={s:ended[s]+running.get(s,0) for s in set(ended)|set(running)}
C=lambda s:'  · %.2f USD'%usd[s] if s in usd else ''
for s,v in per.most_common(): print('%-12s %12s  in %d turns%s'%(s,format(v,','),turns[s],C(s)))
for s in sorted(set(usd)-set(per)): print('%-12s %12s  in 0 turns%s'%(s,'0',C(s)))
tot=sum(per.values()); print('%-12s %12s%s%s'%('all',format(tot,','),'  = %.0f%% of the bound %s'%(100*tot/bound,format(bound,',')) if bound else '',
    '  · %.2f USD, the agents\' own reckoning at list prices'%sum(usd.values()) if usd else ''))
print('counted from seq %d; stage log %d records, seq %d to %d'%(frm,len(st),st[0]['seq'],st[-1]['seq']))

import re
CHK=re.compile(r'just (check|spec|mutant|rules|rehearse|try)|gradlew'); CI=re.compile(r'gh (pr checks|run |pr view)|gh api .*check')
TD=os.path.expanduser(os.environ.get('KP_TRANSCRIPTS','~/.local/share/keporkak/seats/_transcripts'))
t0=T(st[0]); allsum=collections.Counter()
for seat in seats:
    p=next((q for q in (TD+'/%s.log'%seat,TD+'/%s-skeleton.txt'%seat) if os.path.exists(q)),None)
    H('7. %s: quiet for over 2 minutes (no line in its transcript)'%seat)
    if not p: print('no transcript at %s/%s.log'%(TD,seat)); continue
    prev=None; lastcmd=''; tag='other'; sums=collections.Counter()
    for line in open(p,errors='replace'):
        w=line.split(' ',3)
        if len(w)<3 or not re.match(r'20\d\d-\d\d-\d\dT',w[0]) or w[1]!=seat: continue
        try: t=datetime.fromisoformat(w[0].replace('Z','+00:00'))
        except ValueError: continue
        if t<t0: continue
        rest=w[3] if len(w)>3 else ''
        if prev and (t-prev).total_seconds()>120:
            g=(t-prev).total_seconds(); k='waiting for mail' if w[2]=='prompt:' else tag
            sums[k]+=g; print('%s  %-7s %-16s %s'%(lt(prev),d(g),k,'then: '+rest[:70] if w[2]=='prompt:' else 'after: '+lastcmd[:84]))
        if w[2]=='tool' and ' updated: ' in ' '+rest:
            lastcmd=rest.split(' updated: ',1)[1].split(' {"',1)[0]
            if CI.search(lastcmd): tag='CI'
            elif CHK.search(lastcmd): tag='local checks'
        prev=t
    print('sums: '+(' · '.join('%s %s'%(k,d(v)) for k,v in sums.most_common()) or 'none'))
    for k,v in sums.items(): allsum[k]+=v
if seats: H('8. Quiet time over the seats named'); print(' · '.join('%s %s'%(k,d(v)) for k,v in allsum.most_common()) or 'none')
