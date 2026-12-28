#!/usr/bin/env python3
"""Exercise an explicitly supplied official BungeeCord build, on loopback only.

Compile a tiny companion plugin using the SDK embedded in modern official Bungee releases.
No downloads, no Mojang EULA acceptance, no upstream backend required. HTTP(S) requests
from the JVM (including built-in metrics) are routed to a bound, nonlistening local port.
"""
import argparse
import json
from pathlib import Path
import shutil
import socket
import struct
import subprocess
import tempfile
import time
import zipfile

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("server",type=Path)
parser.add_argument("plugin",type=Path)
parser.add_argument("--java",default="java")
parser.add_argument("--javac",default="javac")
parser.add_argument("--log",type=Path)
args=parser.parse_args()
if "/" in args.java or "\\" in args.java:args.java=str(Path(args.java).resolve(strict=True))
if "/" in args.javac or "\\" in args.javac:args.javac=str(Path(args.javac).resolve(strict=True))
server=args.server.resolve(strict=True)
plugin=args.plugin.resolve(strict=True)

def varint(value):
    value &= 0xffffffff
    out=bytearray()
    while value > 127:
        out.append((value&127)|128);value >>= 7
    out.append(value);return bytes(out)

def read_int(stream):
    value=0
    for i in range(5):
        b=stream.read(1)
        if not b:raise EOFError("Missing VarInt")
        value|=(b[0]&127)<<(7*i)
        if b[0]<128:return value
    raise ValueError("VarInt overflow")

def packet(payload):return varint(len(payload))+payload

def ping(port):
    host=b"localhost"
    with socket.create_connection(("127.0.0.1",port),3) as peer:
        peer.settimeout(3)
        peer.sendall(packet(varint(0)+varint(767)+varint(len(host))+host+struct.pack(">H",port)+varint(1))+packet(varint(0)))
        stream=peer.makefile("rb")
        frame=read_int(stream);assert 0<frame<=524288,frame
        assert read_int(stream)==0
        size=read_int(stream);assert 0<size<524288,size
        return json.loads(stream.read(size))

def wait_for(proc,log,predicate,seconds,detail):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        output=log.read_text(errors="replace")
        if predicate(output):return output
        if proc.poll() is not None:raise RuntimeError("Bungee exited during "+detail)
        time.sleep(.1)
    raise TimeoutError(detail)

fixture="""
package meteor.smoke;
import net.md_5.bungee.api.plugin.Plugin;
import me.blueslime.meteor.bungeecord.extensions.MeteorBungeePlugin;
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.text.api.Text;
import java.time.Duration;
import java.util.*;
public final class Fixture extends Plugin {
    private CommandScope scope;
    private CommandRegistration registration;
    public void onEnable(){
        try{
            var meteor=(MeteorBungeePlugin)getProxy().getPluginManager().getPlugin("UniversalMeteor");
            var services=meteor.host().context().services();
            scope=services.require(CommandService.class).openScope(NamespacedKey.parse("smoke:consumer"));
            var number=ArgumentKey.of("number",Integer.class);
            var root=CommandNode.literal("meteor-smoke-echo").aliases("meteor-smoke-alias")
                .executes(CommandExecution.caller(),ctx->CommandResult.success("METEOR_NATIVE_ECHO_"+ctx.argument(number)),
                    Argument.required(number,ArgumentTypes.integer(0,100))).build();
            registration=scope.register(new CommandDefinition(NamespacedKey.parse("smoke:echo"),root));
            var snapshot=new StatusSnapshot(Text.plain("METEOR_NATIVE_STATUS"),new StatusSnapshot.Version("Meteor smoke",767),
                Optional.of(new StatusSnapshot.Players(7,20,List.of())),Optional.empty());
            if(!services.require(StatusPublisher.class).publish(new StatusRules(List.of(),snapshot,Duration.ofMinutes(1),Duration.ZERO)))
                throw new IllegalStateException("Status not published");
            getLogger().info("METEOR_SMOKE_FIXTURE_READY");
        }catch(Exception e){throw new IllegalStateException("Meteor smoke fixture failed",e);}
    }
    public void onDisable(){if(registration!=null)registration.close();if(scope!=null)scope.close();}
}
"""

with tempfile.TemporaryDirectory(prefix="meteor-bungee-smoke-") as temp,socket.socket() as reservation,socket.socket() as blocked:
    root=Path(temp)
    reservation.bind(("127.0.0.1",0));port=reservation.getsockname()[1]
    blocked.bind(("127.0.0.1",0));blocked_port=blocked.getsockname()[1]
    # Hold but do not listen, so the JVM's configured HTTP(S) proxy cannot contact telemetry endpoints.
    (root/"plugins").mkdir();shutil.copy2(plugin,root/"plugins/universalmeteor.jar")
    libs=root/"sdk";libs.mkdir()
    with zipfile.ZipFile(server) as archive:
        for name in archive.namelist():
            if name.startswith("META-INF/libraries/") and name.endswith(".jar"):
                (libs/Path(name).name).write_bytes(archive.read(name))
    jars=sorted(libs.glob("*.jar"))
    if not any("bungeecord-api-" in p.name for p in jars):
        raise ValueError("Expected a modern official BungeeCord bundle with embedded SDK")
    source=root/"Fixture.java";source.write_text(fixture)
    classes=root/"fixture";classes.mkdir()
    import os
    classpath=os.pathsep.join(map(str,[plugin,*jars]))
    subprocess.run([args.javac,"--release","25","-cp",classpath,"-d",str(classes),str(source)],check=True)
    with zipfile.ZipFile(root/"plugins/smoke-fixture.jar","w") as archive:
        archive.writestr("bungee.yml","name: MeteorSmokeFixture\nmain: meteor.smoke.Fixture\nversion: '1'\ndepends: [UniversalMeteor]\n")
        for file in classes.rglob("*.class"):archive.write(file,file.relative_to(classes).as_posix())
    (root/"config.yml").write_text(f"""online_mode: false
ip_forward: false
player_limit: 0
groups: {{}}
permissions:
  default: []
  admin: []
servers:
  lobby:
    address: '127.0.0.1:{blocked_port}'
    restricted: false
    motd: 'Local unused backend'
listeners:
- query_port: {port}
  query_enabled: false
  host: '127.0.0.1:{port}'
  motd: 'Smoke initial'
  max_players: 20
  tab_size: 60
  tab_list: GLOBAL_PING
  forced_hosts: {{}}
  priorities: [lobby]
  force_default_server: true
  bind_local_address: true
  ping_passthrough: false
  proxy_protocol: false
""")
    logfile=root/"smoke.log"
    reservation.close()
    with logfile.open("wb") as log:
        proc=subprocess.Popen([args.java,"-Xms128m","-Xmx512m","-Djava.net.useSystemProxies=false",
            "-Dhttp.proxyHost=127.0.0.1",f"-Dhttp.proxyPort={blocked_port}","-Dhttps.proxyHost=127.0.0.1",
            f"-Dhttps.proxyPort={blocked_port}","-Dhttp.nonProxyHosts=localhost|127.*|[::1]","-jar",str(server)],
            cwd=root,stdin=subprocess.PIPE,stdout=log,stderr=subprocess.STDOUT)
        try:
            wait_for(proc,logfile,lambda t:"METEOR_SMOKE_FIXTURE_READY" in t and "Listening on" in t,60,"Meteor fixture/listener startup")
            reply=ping(port);assert "METEOR_NATIVE_STATUS" in json.dumps(reply),reply
            assert reply["players"]["online"]==7,reply
            print("PASS loopback status:",json.dumps(reply))
            # Verify gateway and dynamically mounted native literal both dispatch to the new runtime.
            time.sleep(.5)
            proc.stdin.write(b"meteor meteor-smoke-echo 41\n");proc.stdin.flush()
            wait_for(proc,logfile,lambda t:"METEOR_NATIVE_ECHO_41" in t,8,"gateway execution")
            proc.stdin.write(b"meteor-smoke-alias 42\n");proc.stdin.flush()
            wait_for(proc,logfile,lambda t:"METEOR_NATIVE_ECHO_42" in t,8,"native alias execution")
            proc.stdin.write(b"end\n");proc.stdin.flush();proc.wait(timeout=30)
            output=logfile.read_text(errors="replace")
            assert proc.returncode==0,proc.returncode
            assert "Meteor retirement blocked" not in output
            print("PASS actual Bungee native status, registered command/gateway/alias and graceful shutdown")
        finally:
            if proc.poll() is None:
                proc.terminate()
                try:proc.wait(timeout=10)
                except subprocess.TimeoutExpired:proc.kill();proc.wait()
            if args.log:
                args.log.parent.mkdir(parents=True,exist_ok=True)
                shutil.copy2(logfile,args.log)
