"""Validate release and emulator artifacts and summarize only completed test runs."""
from pathlib import Path
import json, sys, re, csv, hashlib, zipfile, struct, zlib, math
from rab_safari_tests import source_contract, verify_execution
base = Path(__file__).resolve().parent
main=base/sys.argv[1]
def read(file): return json.loads(file.read_text(encoding='utf-8-sig'))
def sha(path):
    with path.open('rb') as src: return 'sha256:'+hashlib.file_digest(src,'sha256').hexdigest()
def save(path,info):path.write_text(json.dumps(info,indent=2,ensure_ascii=False)+'\n',encoding='utf-8')
def fields(s):return dict(x.split('=',1) for x in s.splitlines() if '=' in x)
def props(s):return json.JSONDecoder().raw_decode(s.split('deviceInfoJson=')[1])[0]

def validate_ime_handoff(report, animated):
    assert report['animated'] == ('true' if animated else 'false')
    assert report['policyCases'] == '16'
    if not animated:
        return report
    for key in ('requestedDuringHide', 'showAccepted', 'requestFocused', 'webFocused', 'webKeyboardResized'):
        assert report[key] == 'true', (key, report[key])
    assert 0 < int(report['requestHeight']) < int(report['initialHeight'])
    heights = json.loads(report['heights'])
    assert isinstance(heights, list) and heights
    assert all(type(height) is int and height >= 0 for height in heights)
    assert int(report['minHeight']) == min(heights)
    assert report['reachedZero'] == ('true' if 0 in heights else 'false')
    assert int(report['webTop']) == int(report['webOrigin'])
    bottom, bar_top = int(report['webBottom']), float(report['barTop'])
    keyboard, window = int(report['keyboardHeight']), int(report['windowHeight'])
    assert keyboard > 0 and abs(bottom - bar_top) <= 2
    assert bottom < window - keyboard
    return report


def png_data(raw):
    assert raw[:8] == b'\x89PNG\r\n\x1a\n'
    offset, header, compressed, ended = 8, None, bytearray(), False
    palette, data_started, data_ended = False, False, False
    while offset < len(raw):
        assert offset + 12 <= len(raw)
        length = struct.unpack('>I', raw[offset:offset+4])[0]
        kind = raw[offset+4:offset+8]
        assert all(65 <= c <= 90 or 97 <= c <= 122 for c in kind) and not kind[2] & 32
        end = offset + 12 + length
        assert end <= len(raw)
        data = raw[offset+8:end-4]
        assert zlib.crc32(kind + data) == struct.unpack('>I', raw[end-4:end])[0]
        assert header is not None or kind == b'IHDR'
        assert kind in (b'IHDR', b'PLTE', b'IDAT', b'IEND') or kind[0] & 32
        if data_started and kind != b'IDAT':
            data_ended = True
        if kind == b'IHDR':
            assert header is None and length == 13
            header = struct.unpack('>IIBBBBB', data)
        elif kind == b'PLTE':
            assert not palette and not data_started and 0 < length <= 768 and length % 3 == 0
            palette = True
        elif kind == b'IDAT':
            assert not data_ended
            data_started = True
            compressed.extend(data)
        elif kind == b'IEND':
            assert length == 0 and end == len(raw)
            ended = True
        offset = end
    assert ended and header is not None and compressed
    width, height, depth, color, compression, filtering, interlace = header
    # PixelCopy screenshots are non-interlaced, 8-bit RGB or RGBA PNGs.
    assert 0 < width <= 8192 and 0 < height <= 8192
    assert depth == 8 and color in (2, 6) and (compression, filtering, interlace) == (0, 0, 0)
    row_bytes = width * (3 if color == 2 else 4)
    expected = (row_bytes + 1) * height
    decoder = zlib.decompressobj()
    pixels = decoder.decompress(compressed, expected + 1)
    assert decoder.eof and not decoder.unused_data and not decoder.unconsumed_tail and len(pixels) == expected
    assert all(pixels[y * (row_bytes + 1)] <= 4 for y in range(height))
    return width, height, 3 if color == 2 else 4, pixels


def png_size(raw):
    return png_data(raw)[:2]


def png_region_digest(raw, box):
    """Hash decoded RGBA pixels in one crop, independent of PNG encoding."""
    width, height, channels, filtered = png_data(raw)
    left, top, right, bottom = box
    assert 0 <= left < right <= width and 0 <= top < bottom <= height
    row_bytes = width * channels
    previous = bytearray(row_bytes)
    digest = hashlib.sha256(struct.pack('>II', right - left, bottom - top))
    for y in range(bottom):
        offset = y * (row_bytes + 1)
        method = filtered[offset]
        row = bytearray(filtered[offset+1:offset+1+row_bytes])
        if method == 1:
            for x in range(channels, row_bytes):
                row[x] = (row[x] + row[x-channels]) & 255
        elif method == 2:
            row = bytearray((value + previous[x]) & 255 for x, value in enumerate(row))
        elif method == 3:
            for x in range(row_bytes):
                row[x] = (row[x] + ((row[x-channels] if x >= channels else 0) + previous[x]) // 2) & 255
        elif method == 4:
            for x in range(row_bytes):
                a = row[x-channels] if x >= channels else 0
                b = previous[x]
                c = previous[x-channels] if x >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p-a), abs(p-b), abs(p-c)
                predictor = a if pa <= pb and pa <= pc else b if pb <= pc else c
                row[x] = (row[x] + predictor) & 255
        if y >= top:
            crop = row[left*channels:right*channels]
            if channels == 3:
                rgba = bytearray(b'\xff' * ((right-left)*4))
                for c in range(3):
                    rgba[c::4] = crop[c::3]
                crop = rgba
            digest.update(crop)
        previous = row
    return digest.hexdigest()


def validate_replay_manifest(report):
    """The sampled mount is approximate and is never treated as the intro clock."""
    assert type(report['format']) is int and report['format'] == 1
    assert report['phase'] == '12-replay' and report['complete'] is True
    for key, expected in [('sampleIntervalMs', 16), ('durationMs', 2400), ('mountObservationResolutionMs', 16)]:
        assert type(report[key]) is int and report[key] == expected, key
    assert type(report['clockStartedAtMs']) is int and report['clockStartedAtMs'] >= 0
    assert report['mountObservation'] == 'First sampled welcome presence, not the exact intro clock'
    frames = report['frames']
    assert isinstance(frames, list) and len(frames) == 150
    mounted_at, next_at = None, None
    for sample_ms, frame in zip(range(16, 2401, 16), frames):
        for key in ('sampleMs', 'clockElapsedMs'):
            assert type(frame[key]) is int and frame[key] == sample_ms, (key, sample_ms, frame[key])
        assert type(frame['welcomeMounted']) is bool and type(frame['nextPresent']) is bool
        assert type(frame['nextCount']) is int and frame['nextCount'] in (0, 1)
        assert frame['nextPresent'] == (frame['nextCount'] == 1)
        if frame['welcomeMounted'] and mounted_at is None:
            mounted_at = sample_ms
        if mounted_at is not None:
            assert frame['welcomeMounted'], ('welcome unmounted', sample_ms)
        if frame['nextPresent']:
            assert frame['welcomeMounted'] and frame['nextEnabled'] is True
            if next_at is None:
                next_at = sample_ms
            bounds = frame['nextBounds']
            assert isinstance(bounds, dict) and set(bounds) == {'left', 'top', 'right', 'bottom'}
            assert all(type(value) in (int, float) and math.isfinite(value) for value in bounds.values())
            assert 0 <= bounds['left'] < bounds['right'] <= 1080
            assert 0 <= bounds['top'] < bounds['bottom'] <= 2400
        else:
            assert frame['nextEnabled'] is None and frame['nextBounds'] is None
            assert next_at is None, ('next disappeared', sample_ms)
    assert mounted_at is not None and next_at is not None
    for key in ('firstMountedSampleMs', 'firstMountedClockElapsedMs'):
        assert type(report[key]) is int and report[key] == mounted_at, key
    # Three 16 ms frames cover mount observation, LaunchedEffect startup and
    # sampled semantics visibility. The strict intro-clock boundary is tested
    # separately on device. This manifest never advances that clock itself.
    tolerance = 48
    assert abs(next_at - mounted_at - 1488) <= tolerance, ('next appearance', mounted_at, next_at)
    tail = frames[-8:]
    assert tail[0]['sampleMs'] - mounted_at >= 1552 + 32
    assert all(frame['nextPresent'] and frame['nextEnabled'] is True for frame in tail)
    assert all(frame['nextBounds'] == tail[0]['nextBounds'] for frame in tail), 'tail action bounds moved'
    return dict(firstMountedSampleMs=mounted_at, firstNextSampleMs=next_at,
                nextRelativeToObservedMountMs=next_at-mounted_at, nextToleranceMs=tolerance,
                stableTailStartMs=tail[0]['sampleMs'], stableTailFrames=len(tail))


def validate_replay(z, names):
    expected = [f'device-info/welcome-12-replay-{sample:04d}.png' for sample in range(16, 2401, 16)]
    assert sorted(names) == expected
    manifest = json.loads(z.read('device-info/welcome-12-replay-manifest.json'))
    state = validate_replay_manifest(manifest)
    hashes = []
    for name in expected:
        raw = z.read(name)
        assert png_size(raw) == (1080, 2400), name
        hashes.append(hashlib.sha256(raw).hexdigest())
    adjacent = sum(a != b for a, b in zip(hashes, hashes[1:]))
    longest = current = 1
    for a, b in zip(hashes, hashes[1:]):
        current = current + 1 if a == b else 1
        longest = max(longest, current)
    # Compare decoded content, excluding status and navigation bars. Distinct
    # PNG encodings and system-clock updates cannot manufacture phase motion.
    region = (54, 120, 1026, 2280)
    decoded = {}
    def content(sample, box=region):
        raw = z.read(expected[sample // 16 - 1])
        key = (hashlib.sha256(raw).digest(), box)
        if key not in decoded:
            decoded[key] = png_region_digest(raw, box)
        return decoded[key]
    mounted = state['firstMountedSampleMs']
    phase_samples = {
        'flight': (mounted + 192, mounted + 448),
        'textHandoff': (mounted + 880, mounted + 1440),
        'actions': (mounted + 1440, mounted + 1600),
    }
    resting_bounds = manifest['frames'][-1]['nextBounds']
    action_region = (max(54, math.floor(resting_bounds['left']) - 16),
                     max(120, math.floor(resting_bounds['top']) - 96),
                     min(1026, math.ceil(resting_bounds['right']) + 16),
                     min(2280, math.ceil(resting_bounds['bottom']) + 32))
    phases = {}
    for phase, samples in phase_samples.items():
        assert all(16 <= sample <= 2400 and sample % 16 == 0 for sample in samples)
        box = action_region if phase == 'actions' else region
        digests = [content(sample, box) for sample in samples]
        assert digests[0] != digests[1], ('static replay phase', phase, samples)
        phases[phase] = dict(samplesMs=list(samples), relativeToObservedMountMs=[sample-mounted for sample in samples],
                             region=list(box), decodedPixelDigests=digests)
    tail_samples = list(range(2288, 2401, 16))
    tail_digests = [content(sample) for sample in tail_samples]
    assert len(set(tail_digests)) == 1, 'final replay content did not settle'
    return dict(count=150, distinct=len(set(hashes)), step=16, adjacentChanges=adjacent,
                longestDuplicateRun=longest, distinctBasis='complete PNG bytes',
                manifest=state, phases=phases, stableTailRegion=list(region),
                stableTailPixelDigest=tail_digests[0])

run=read(main/'run.json')
pkg=read(main/'package-check.json')
assert pkg['build']['commit']==run['head_sha'] and pkg['build']['run']==run['id']
safari_contract=source_contract(run['head_sha'])

def inspect(root):
    info=read(root/'run.json'); jobs=read(root/'jobs.json'); files=read(root/'artifacts.json'); normal=root==main
    assert str(info['id'])==root.name and info['head_sha']==run['head_sha'] and info['head_branch']=='feat/safari-ui'
    assert info['conclusion']=='success' and info['event']=='workflow_dispatch'
    assert all(j['conclusion']=='success' or (j['name'] in ['publish-preview-apk','camera'] and j['conclusion']=='skipped') for j in jobs)
    assert len([j for j in jobs if j['conclusion']=='success'])==(6 if normal else 3)
    assert len(files)==(5 if normal else 3)
    out={'run':info['id'],'revision':info['head_sha'],'url':info['html_url'],'suites':{}}
    for item in files:
        name=item['name']; artifact=root/(name+'.zip')
        assert sha(artifact)==item['digest'] and artifact.stat().st_size==item['size_in_bytes']
        if name=='m0-vault-upgrade':
            assert normal and 'vaultUpgrade' not in out
            from rab_upgrade_evidence import verify
            out['vaultUpgrade']=verify(root)
            print('PASS 0.2.102 vault upgrade, 2 phases verified separately')
            continue
        if name=='m0-apks':
            assert normal and item['digest']==pkg['build']['artifactDigest']
            continue
        with zipfile.ZipFile(artifact) as z:
            assert z.testzip() is None
            def txt(key):return z.read(key).decode('utf-8','replace')
            def ins(key):return txt('instrument-'+key+'.log')
            def metric(key):return fields(txt('device-info/'+key+'.txt'))
            def rows(key):return list(csv.DictReader(txt('device-info/'+key+'.csv').splitlines()))
            def frames(prefix):
                names=[n for n in z.namelist() if n.startswith('device-info/motion-'+prefix) and n.endswith('.png')]
                return {'count':len(names),'distinct':len({hashlib.sha256(z.read(n)).hexdigest() for n in names})}
            results=json.loads(txt('suite-summary.json'))
            assert results['result']=='PASS' and results['failureCount']==0
            counts={}
            for key in z.namelist():
                if key.startswith('instrument-') and key.endswith('.log'):
                    s=txt(key); match=re.search(r'^OK \((\d+) tests?\)',s,re.M)
                    assert match and 'FAILURES!!!' not in s, key
                    counts[key[11:-4]]=int(match[1])
            device=props(ins('BridgeReleaseTest')); sdk=device['sdkInt']; assert 'api'+str(sdk)+'_' in name
            assert device['pageSizeBytes']==results['expectPageSizeBytes']==(16384 if sdk==36 else 4096)
            assert device['osArch']=='x86_64' and device['nativeElfAlignmentVerified'] and not device['appDebuggable']
            if sdk==36:assert 'pageSizeCompat=0' in txt('package-dump.txt')
            scales=fields(txt('animation-scales.txt'));assert len(scales)==3
            assert all((v=='null' or float(v)>0) if normal else float(v)==0 for v in scales.values()),scales
            for klass,n in {'SafariUiTest':safari_contract['expectedCount'], 'VoiceSearchTest':5, 'RabWelcomeTest':1, 'BrowserRoleTest':2, 'TabReorderTest':4, 'QrScannerTest':4,'BrowserIdentityTest':4, 'WindowLinkTest':4,'PageEdgeTest':1,'RabFeaturesTest':4,'RabUserScriptsTest':4,'RabPasswordVaultTest':4,
                           'AppLinkTest':6,'DownloadTest':14 if run['run_number']>=66 else 13,'AddressBarInputUiTest':3,'DownloadNotificationTest':1}.items():
                assert counts[klass]==n,(klass,counts[klass])
            assert 'welcomeResult=firstRun=true restored=true custom=true cancel=true roleUnchanged=true replay=true' in ins('RabWelcomeTest')
            if run['run_number'] >= 97: assert 'replay=true stableStepTouch=true' in ins('RabWelcomeTest')
            ext=txt('external-death-tests.log')
            assert 'A08 external SIGKILL + cold start PASS' in ext and 'A09 external renderer SIGKILL isolated from host PASS' in ext
            if device['multiProfileSupported']:
                cold=props(txt('t04-kill-phase2.log'));assert cold['normal_cookie_preserved'] and cold['normal_cookie_field_checked']
            dl=ins('DownloadTest'); total,peak,slices=re.search(r'DOWNLOAD verified bytes=(\d+) parallel=(\d+) slices=(\[.*?\])',dl).groups()
            saved,remain=map(int,re.search(r'DOWNLOAD resumed=(\d+) remaining=(\d+)',dl).groups())
            assert int(peak)==4 and saved+remain==int(total)==2097289 and min(saved,remain)>0
            intervals=[(int(a),int(b)) for a,b in re.findall(r'\((\d+), (\d+)\)',slices)]
            assert len(intervals)==4 and intervals[0][0]==0 and intervals[-1][1]==int(total)-1 and all(i[1]+1==j[0] for i,j in zip(intervals,intervals[1:]))
            agent=ins('BrowserIdentityTest'); pairs=re.findall(r'matchedRequestHeader=true marker=(.+?) desktop=(true|false) width=(\d+)',agent)
            widths={k:sorted({int(w) for _,a,w in pairs if a==k}) for k in ('false','true')}
            assert min(widths['true'])>max(widths['false'])
            assert all(any(tag in a for a,_,_ in pairs) for tag in ['iPhone','iPad','SymbianOS','Trident/7.0','Macintosh','Windows NT'])
            suite={'api':sdk,'animation':normal,'pageSize':device['pageSizeBytes'],'tests':sum(counts.values()),'counts':counts,
                   'download':dict(peak=int(peak),bytes=int(total),resumed=saved,remaining=remain),'viewportWidths':widths,'artifact':item['digest']}
            suite['safariUiSource']=verify_execution(ins('SafariUiTest'),txt('instrument-SafariUiTest-runner.txt'),safari_contract)
            geometry=re.findall(r'scannerBounds=window=Rect\.fromLTRB\(0\.0, 0\.0, (\d+\.0), (\d+\.0)\) safe=Rect\((\d+), (\d+) - (\d+), (\d+)\) album=Rect\.fromLTRB\(([\d.]+), ([\d.]+), ([\d.]+), ([\d.]+)\) clearancePx=([\d.]+)',ins('QrScannerTest'))
            assert len(geometry)>=5, (sdk,geometry)
            measured={}
            for entry in geometry:
                w,h,sl,st,sr,sb,l,t,r,b,gap=map(float,entry)
                assert 0<=sl<=l<r<=sr<=w and 0<=st<=t<b<=sb<=h and sb-b==gap and gap>=32
                key='portrait' if h>w else 'landscape'
                measured[key]=dict(screen=[w,h],safe=[sl,st,sr,sb],album=[l,t,r,b],clearance=gap)
            assert set(measured)=={'portrait','landscape'}
            suite['scanner']=measured
            for shot in ['motion-60-footer-news', 'rab-extensions']:
                assert len(z.read('device-info/'+shot+'.png'))>1000,shot
            # Password windows deliberately prohibit screenshots. UI tests assert FLAG_SECURE.
            assert 'device-info/rab-passwords.png' not in z.namelist()
            if sdk==35:
                home = z.read('device-info/motion-70-home-compact.png')
                assert len(home) > 1000 and png_size(home) == (1080, 2400)
                assert counts['EmulatorPasswordVaultTest']==1
                assert 'rabVaultSave=credentialOnly=true cancelledCleanly=true retry=true reopened=true updatedReopened=true' in ins('EmulatorPasswordVaultTest')
                assert 'rabVault=auth=true encrypted=true metadataEncrypted=true fill=true originBound=true update=true locked=true tamperRetained=true missingKeyRetained=true' in ins('EmulatorPasswordVaultTest')
                vault_fixture=txt('vault-fixture.txt')
                assert 'Pin set' in vault_fixture and 'Lock credential cleared' in vault_fixture
                suite['localVault']={'credentialOnly':True,'cancelledCleanly':True,'retry':True,'reopened':True,'updatedReopened':True,'auth':True,'encrypted':True,'originBound':True,'fill':True,'update':True,'locked':True,'tamperRetained':True,'missingKeyRetained':True,'fixtureRestored':True}
                assert counts['EmulatorAutofillTest']==1
                assert 'rabAutofill=suggestion=true savePrompt=true declined=true' in ins('EmulatorAutofillTest')
                forms=fields(txt('autofill-fixture.txt')); assert forms['original']==forms['restored'] and forms['fixture']=='dev.m0browser.test/.FixtureAutofillService'
                suite['systemAutofill']={'suggestion':True,'prompt':True,'declined':True,'restored':True}
                for shot in ['welcome-14-preset-6','welcome-14-preset-7','motion-68-palette-night-accent_6','motion-68-palette-night-accent_7']:
                    assert len(z.read('device-info/'+shot+'.png'))>1000,shot
                assert counts['EmulatorVoiceTest']==1
                assert 'voiceResult=denied=true retry=true SpeechRecognizer=true synthetic=true editable=true sameTab=true' in ins('EmulatorVoiceTest')
                assert 'voiceFallback=unavailable=true keyboard=true settings=false sameTab=true' in ins('EmulatorVoiceTest')
                for shot in ['launcher-icon','voice-denied','voice-keyboard','motion-67-black-day','welcome-01-start','welcome-03-green','welcome-04-mixer','welcome-06-role','welcome-08-menu','welcome-10-more','welcome-11-preview']:
                    assert len(z.read('device-info/'+shot+'.png'))>1024,shot
                if run['run_number']>=68:
                    for title,size in [('welcome-13-wide',(2400,1080)),('motion-68-welcome-night',(1080,2400)),('motion-68-palette-night',(1080,2400))]:
                        raw=z.read('device-info/'+title+'.png');assert struct.unpack('>II',raw[16:24])==size
                if normal:
                    sequence={}
                    for key,n in [('02-palette',32),('05-role',16),('07-browse',13),('09-more',10),('12-replay',150)]:
                        names=[p for p in z.namelist() if p.startswith('device-info/welcome-'+key+'-') and p.endswith('.png')]
                        unique=len({hashlib.sha256(z.read(p)).hexdigest() for p in names})
                        assert len(names)==n, (key,n,len(names),unique)
                        step=16 if key in ['12-replay','02-palette'] else 32
                        assert sorted(names)==[f'device-info/welcome-{key}-{j*step:04d}.png' for j in range(1,n+1)],key
                        if key=='12-replay' and run['run_number']>=98:
                            sequence[key]=validate_replay(z,names)
                            continue
                        assert unique>=7,(key,unique)
                        if key=='12-replay':assert unique>=118,(key,unique)
                        if key=='02-palette':assert unique>=25,(key,unique)
                        sequence[key]=dict(count=n,distinct=unique,step=step)
                    suite.update(welcome=sequence)
                fixture=fields(txt('voice-fixture.txt')); assert fixture['original']==fixture['restored']
                assert 'FixtureRecognitionService' in fixture['fixture']
                for png in ['background-day','background-night','voice-draft','download-06-thread-editor','download-07-thread-error','motion-66-white-day','motion-66-white-tabs-night']:
                    assert len(z.read('device-info/'+png+'.png'))>1000
                if run['run_number']>=66:
                    assert len(z.read('device-info/download-08-voice-and-downloads.png'))>1000
                    assert 'savedDownloadKeepsVoiceAndBackReachableOnANewTab' in txt('instrument-DownloadTest-runner.txt')
                reorder=frames('65-reorder');assert reorder['count']==5 and reorder['distinct']>=4,reorder
                suite.update(voice=dict(denied=True,retried=True,synthetic=True,restored=True,keyboard=True,settings=False),reorder=reorder)
                assert counts['EmulatorCameraTest']==1 and 'denied=true retry=true CameraX=true confirmed=true sameTab=true' in ins('EmulatorCameraTest')
                assert 'preset=IPAD desktop=true' in ins('IdentityStartupTest_restoreOnNextLaunch')
                for key,shape in [('qr-landscape',(2400,1080)),('qr-scanner',(1080,2400)),('qr-result',(1080,2400)),('qr-camera-result',(1080,2400))]:
                    f='device-info/'+key+'.png';image=z.read(f); assert image[:8]==b'\x89PNG\r\n\x1a\n' and struct.unpack('>II',image[16:24])==shape
                edge=metric('page-edge'); assert all(edge[k]=='true' for k in ('lastTapped','fixedTapped','fullGaps','compactGaps','pinchRestored'))
                address_back=metric('address-back-edit')
                assert address_back['heightChanges']=='0' and address_back['webKeyboardResized']=='true'
                assert address_back['restored']==edge['window']=='2400'
                suite['addressKeyboard']={'backHeightStable':True,'webKeyboardResized':True,'restored':True}
                suite['imeHandoff']=validate_ime_handoff(metric('address-ime-handoff'), normal)
                assert metric('restored-edge')['webBottom']==edge['window']=='2400'
                before,after=txt('device-info/section-window.txt').splitlines();assert before[7:]==after[6:]
                scrub=rows('section-scrub');assert len(scrub)==7
                drift=max(abs(float(row['actualX'])-float(row['expectedX'])) for row in scrub); assert drift<=3
                menu={r['phase']:{k:float(v) for k,v in r.items() if k!='phase'} for r in rows('menu-geometry')}
                anchor=menu['button'];target=menu['open'];gap=anchor['top']-target['top']-target['height'];assert 0<gap<50
                if normal:
                    seed=menu['origin']
                    for k,d in [('left','width'),('top','height')]:
                        assert abs(seed[k]+seed[d]/2-anchor[k]-anchor[d]/2)<=1
                    for key in ['opening','closing']:
                        content=menu[key+'-content'];glass=menu[key]
                        assert all(abs(content[k]-target[k])<=2 for k in ('left','top','width','height'))
                        assert glass['width']/target['width']>glass['height']/target['height']+.07
                    for key,n in [('56-open',23),('57-close',16),('61-pinch-land',14),('62-spread-land',14)]:
                        seq=frames(key);assert seq['count']>=n and seq['distinct']>=7,(key,seq)
                suite.update(camera=True,edge=edge,menu=menu,gapPx=gap,topDragMaxDeviationPx=drift,frames=frames(''))
                if not normal:
                    upgrade=fields(txt('upgrade.txt')); cold=props(txt('upgrade-after.log'))
                    assert 'In-place update PASS' in txt('upgrade.txt') and int(upgrade['source_run'])==pkg['prior']['run']
                    assert upgrade['before_uid']==upgrade['after_uid'] and re.fullmatch('uid:[0-9]+',upgrade['after_uid'])
                    for prefix,kind in [('before','prior'),('after','build')]:
                        assert upgrade[prefix+'_sha256']==pkg[kind]['sha256']
                        assert int(upgrade[prefix+'_version_code'])==pkg[kind]['code']
                    assert cold['normal_cookie_preserved'] and cold['normal_cookie_field_checked'] and cold['old_profile_name']!=cold['new_profile_name']
                    out['upgrade']=dict(**upgrade,cookie=True,privateProfileChanged=True)
            print('Run',root.name,'API',sdk,'passed',suite['tests'],'instrumented tests, widths',widths)
            out['suites'][sdk]=suite
    assert set(out['suites'])=={29,35,36}
    assert ('vaultUpgrade' in out)==normal
    out['tests']=sum(s['tests'] for s in out['suites'].values());save(root/'acceptance-rab.json',out);return out
if __name__=='__main__':
    parts=[inspect(base/k) for k in sys.argv[1:]]
    print('Total instrumented test executions',sum(p['tests'] for p in parts))
    if len(parts)==2:print('Verified upgrade',parts[1]['upgrade'])
