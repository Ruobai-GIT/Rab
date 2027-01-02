"""Require two real Android 15 vault checks against a pinned signed release."""
import hashlib, json, re, sys, zipfile
from pathlib import Path
if not __debug__:raise RuntimeError('Use plain Python for verification')
PREV='311b03ccc93f4222ae1e192f7cf6f1c05e13710f90ec6a34152b1f96079cfc19'
SIGNER='4733acb721a44b28029cadd6dfafb26e8d98f8930136ab95eb0cecb28a498609'
ART='m0-vault-upgrade'
def read(path):return json.loads(path.read_text('utf-8-sig'))
def sha(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def validate_payload(raw,run,version,commit,new,tests):
    assert 1<=len(raw)<=4096 and raw.endswith(b'\n')
    uid=re.search(rb'^before_uid=([1-9][0-9]{3,7})$',raw,re.M)
    assert uid;uid=uid[1].decode('ascii')
    d={}
    for row in raw.decode('ascii').splitlines():
        k,v=row.split('=',1); assert k not in d;d[k]=v
    result={'run_id':str(run),'run_number':str(version),'commit':commit,'before_sha256':PREV,'after_sha256':new,'test_sha256':tests,
        'before_version_code':'20102','after_version_code':str(20000+version),'before_uid':uid,'after_uid':uid,
        'stage':'complete','lock_restored':'true','result':'PASS'}
    hashes=None
    for phase,code in (('seed',20102),('verify',20000+version)):
        value=d.pop(phase)
        m=re.fullmatch(rf'phase={phase} code={code} uid={uid} ciphertext=([0-9a-f]{{64}}) row=([0-9a-f]{{64}}) authenticated=true read=true locked=true',value)
        assert m and m[1]!=m[2] and (not hashes or hashes==m.groups()),phase
        hashes=m.groups()
    assert d==result
    return {**result,'ciphertext':hashes[0],'row':hashes[1],'checks':2,'authenticated':True,'read':True,'locked':True}
def verify(root):
    root=Path(root);info=read(root/'run.json');build=read(root/'package-check.json')['build'];commit=info['head_sha'];run=info['id'];version=info['run_number']
    assert str(run)==root.name and build['run']==run and build['commit']==commit and info['event']=='workflow_dispatch'
    assert info['head_branch']=='feat/safari-ui' and info['path']=='.github/workflows/m0.yml' and info['conclusion']=='success'
    assert info['repository']['full_name']=='Ruobai-GIT/Rab' and info['repository']['id']==1509667314
    assert build['code']==20000+version>20107 and build['signer']==SIGNER and build['package']=='dev.m0browser'
    job,=[j for j in read(root/'jobs.json') if j['name']=='vault-upgrade']
    assert job['head_sha']==commit and job['run_id']==run and job['conclusion']=='success' and job['status']=='completed'
    assert all(s['conclusion']=='success' for s in job['steps'] if not s['name'].startswith('Post '))
    for key in ['Check the published baseline and all three APK signatures','Save a synthetic account in 0.2.102 and reopen it after an in-place update']:
        assert sum(s['name']==key and s['conclusion']=='success' for s in job['steps'])==1
    artifacts=read(root/'artifacts.json')
    def archive(name):
        entry,=[i for i in artifacts if i['name']==name];wf=entry['workflow_run'];zip_path=root/(name+'.zip')
        assert wf['id']==run and wf['repository_id']==wf['head_repository_id']==1509667314 and wf['head_sha']==commit and wf['head_branch']=='feat/safari-ui'
        if name==ART:assert job['started_at']<=entry['created_at']<=job['completed_at']
        assert not entry['expired'] and zip_path.stat().st_size==entry['size_in_bytes'] and 'sha256:'+sha(zip_path)==entry['digest']
        if name=='m0-apks':assert build['artifactDigest']==entry['digest']
        return zipfile.ZipFile(zip_path)
    with archive('m0-apks') as z:
        def apk(filename):
            assert z.namelist().count(filename)==1
            with z.open(filename) as f:expected=hashlib.file_digest(f,'sha256').hexdigest()
            assert sha(root/'m0-apks'/filename)==expected
            return expected
        new=apk('android-app-release.apk');tests=apk('android-app-release-androidTest.apk')
        assert new==build['sha256'] and len({new,tests,PREV})==3
    with archive(ART) as z:
        assert z.namelist()==['result.txt'] and z.getinfo('result.txt').file_size<=4096
        raw=z.read('result.txt');assert raw==(root/ART/'result.txt').read_bytes()
    return validate_payload(raw,run,version,commit,new,tests)
if __name__=='__main__':
    root=Path(__file__).resolve().parent/sys.argv[1];result=verify(root)
    (root/'vault-upgrade-verified.json').write_text(json.dumps(result,indent=2)+'\n','utf8')
    print('PASS signed 0.2.102 in-place vault upgrade, old and new authentication, UID, ciphertext, record, re-lock, system restoration',result['after_version_code'])
