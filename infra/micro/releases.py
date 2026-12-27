"""Content-addressed Java releases. A rollback never changes a database, file store or Redis."""
from __future__ import annotations

import hashlib
import json
import re
import secrets
import shutil
from datetime import datetime, timezone
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

import lab

STORE = lab.LOCAL / 'releases'
SERVICES = ('gateway',*lab.SERVICES)


def filename(service):
    if service not in SERVICES:
        raise ValueError('Unknown Java unit')
    return f'enjoy-{service}-1.0-SNAPSHOT.jar'


def built(service):
    return lab.ROOT / 'backend' / ('enjoy-'+service) / 'target' / filename(service)


def copy(env, service):
    return lab.LOCAL / env / 'runtime' / service / filename(service)


def checksum(path):
    with Path(path).open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def pointer(env):
    if env not in lab.ENVS:
        raise ValueError('Release staging only supports dev and test')
    return STORE / env / 'pinned.json'


def object_path(value):
    if not re.fullmatch(r'[a-f0-9]{64}', value):
        raise ValueError('Bad package digest')
    return STORE / 'objects' / (value + '.jar')


def read(env, name):
    if not re.fullmatch(r'[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}',name):
        raise ValueError('Invalid release ID')
    record = json.loads((pointer(env).parent / (name+'.json')).read_text('utf8'))
    if set(record['jars']) != set(SERVICES) or record['env']!=env or record['id']!=name:
        raise ValueError('Invalid release contents')
    return record


def selected(env, service):
    if env not in lab.ENVS or not pointer(env).is_file():
        return built(service)
    pin = json.loads(pointer(env).read_text('utf8'))
    if pin['release']=='workspace':
        return built(service)
    record = read(env,pin['release'])
    sha = record['jars'][service]
    file = object_path(sha)
    if checksum(file)!=sha:
        raise RuntimeError('Damaged release: '+service)
    return file


def versions(path, postgres=False):
    prefix='BOOT-INF/classes/db/'+('postgresql/' if postgres else '')+'migration/V'
    with ZipFile(path) as archive:
        return {Path(name).stem:hashlib.sha256(archive.read(name).decode('utf8').replace('\r\n','\n').encode()).hexdigest()
                for name in archive.namelist() if name.startswith(prefix) and name.endswith('.sql')}


def _check_libraries(service, entries, pins):
    versions = {}
    for name, expected in pins.items():
        pattern = re.compile(r"BOOT-INF/lib/" + re.escape(name) + r"-(\d[^/]*)\.jar")
        actual = sorted(m[1] for path in entries if (m := pattern.fullmatch(path)))
        if len(actual) != 1 or (expected and actual[0] != expected):
            raise RuntimeError(f"Unexpected packaged {name} in {service}: {actual}, expected {expected or 'one version'}")
        versions[name] = actual[0]
    return versions


def check_packaged():
    """Check the repackaged runtime, not only the effective POM of a shared dependency."""
    pom = ElementTree.parse(lab.ROOT / "backend/pom.xml")
    ns = {"": "http://maven.apache.org/POM/4.0.0"}

    def version(key):
        value = pom.findtext(key, namespaces=ns)
        if not value:
            raise RuntimeError("Missing parent POM version " + key)
        return value

    common = {"spring-boot": version("parent/version"), "spring-cloud-loadbalancer": None,
              "netty-common": None, "sentinel-core": None, "nacos-client": None}
    alibaba = version("properties/spring-cloud-alibaba.version")
    for starter in ("nacos-discovery", "nacos-config", "sentinel"):
        common["spring-cloud-starter-alibaba-" + starter] = alibaba
    business = {"redisson": version("properties/redisson.version"), "postgresql": None}
    for name in ("client", "common", "remoting"):
        business["rocketmq-" + name] = version("properties/rocketmq.version")
    result = {}
    for service in SERVICES:
        pins = dict(common)
        if service == "gateway":
            pins.update({"spring-cloud-gateway-server-webflux": None,
                         "spring-cloud-alibaba-sentinel-gateway": alibaba})
        else:
            pins.update(business)
            if service != "search":
                pins["mybatis-plus-spring-boot4-starter"] = version("properties/mybatis-plus.version")
        with ZipFile(built(service)) as package:
            result[service] = _check_libraries(service, package.namelist(), pins)
    for name in (*common, *business):
        if len({values[name] for values in result.values() if name in values}) != 1:
            raise RuntimeError("Inconsistent packaged library: " + name)
    return result


def require_capabilities(profile, artifacts):
    """Matching SQL history alone does not prove cloud support or the new callback routes."""
    if not profile:
        return
    for service, path in artifacts.items():
        with ZipFile(path) as archive:
            names = set(archive.namelist())

            def library(artifact):
                return any(n.startswith("BOOT-INF/lib/" + artifact + "-") and n.endswith(".jar") for n in names)

            if profile.config["discovery"]:
                if not library("enjoy-discovery") or (service == "gateway" and
                        "BOOT-INF/classes/com/enjoyrent/edge/EdgeFlow.class" not in names):
                    raise RuntimeError("Missing cloud support in " + service)
            if service in profile.postgres:
                if not library("postgresql") or not library("enjoy-platform"):
                    raise RuntimeError("Missing PostgreSQL support in " + service)
                installed = profile.history(service)
                if not installed or versions(path,postgres=True) != installed:
                    raise RuntimeError("PostgreSQL migration mismatch for " + service)
            if profile.config["plan"] == "off":
                continue
            if service == "gateway":
                routes = set(archive.read("BOOT-INF/classes/routes.tsv").decode("utf8").splitlines())
                if not {"GET\t/api/rent-assistant/vector-context\tsearch",
                        "POST\t/api/rent-assistant/vector-candidates\tsearch"} <= routes:
                    raise RuntimeError("Gateway missing vector callback routes")
            if service == "search" and "BOOT-INF/classes/com/enjoyrent/search/SemanticController.class" not in names:
                raise RuntimeError("Search release lacks semantic endpoints")


def check_selected(env, profile):
    require_capabilities(profile, {s: selected(env,s) for s in SERVICES})


def compatible(env, artifacts):
    # Reject rollback across a migration, including a revision edited after it was installed.
    active=lab.runtime(env)
    require_capabilities(active, artifacts)
    for service in lab.SERVICES:
        if active and service in active.postgres:
            continue
        with lab.connect('ms_'+env+'_'+service) as db, db.cursor() as c:
            c.execute("SELECT version,checksum FROM migration_history WHERE version LIKE 'V%'")
            installed = dict(c.fetchall())
        if not installed or versions(artifacts[service])!=installed:
            raise RuntimeError('Migration mismatch for '+service+'. Refusing code rollback.')


def archive(env):
    import runner
    runner.check()
    folder = pointer(env).parent
    folder.mkdir(parents=True, exist_ok=True)
    (STORE/'objects').mkdir(exist_ok=True)
    artifacts = {s:copy(env,s) for s in SERVICES}
    compatible(env,artifacts)
    record = dict(env=env, jars={})
    for service,path in artifacts.items():
        runner.check()
        value = checksum(path)
        dest = object_path(value)
        if not dest.exists():
            tmp = dest.with_suffix('.part-'+secrets.token_hex(8))
            with tmp.open('xb') as out, path.open('rb') as src:
                shutil.copyfileobj(src,out)
            if checksum(tmp) != value:
                raise RuntimeError('Package copy failed')
            tmp.rename(dest)
        if checksum(dest)!=value:
            raise RuntimeError('Existing archive corrupt: '+service)
        record['jars'][service] = value
    previous = sorted(folder.glob('????????T??????Z-????????.json'))
    if previous and read(env,previous[-1].stem)['jars']==record['jars']:
        name = previous[-1].stem
    else:
        name = datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-')+secrets.token_hex(4)
        record['id'] = name
        lab.write_json(folder / (name+'.json'),record)
    print('Java release',env,name,'compatible with all 7 migration histories',flush=True)
    return name


def prepare(env, name):
    artifacts = {s:built(s) for s in SERVICES}
    if name != 'workspace':
        record = read(env,name)
        for s, value in record['jars'].items():
            artifacts[s]=object_path(value)
            if checksum(artifacts[s])!=value:
                raise RuntimeError('Corrupt release object: '+s)
    if not all(f.is_file() for f in artifacts.values()):
        raise RuntimeError('Build all Java units first')
    compatible(env,artifacts)
    return artifacts


def activate(env, name):
    import runner
    runner.check()
    if any(runner.owned(runner.path(env,s)) for s in (*runner.PORTS,'demo')):
        raise RuntimeError('Stop this environment before changing its release')
    prepare(env,name)
    target = pointer(env)
    target.parent.mkdir(parents=True,exist_ok=True)
    lab.write_json(target,dict(release=name))
    print('Selected Java release',env,name,flush=True)
