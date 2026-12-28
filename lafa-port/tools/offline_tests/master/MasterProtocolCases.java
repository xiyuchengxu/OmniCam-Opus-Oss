package local.jiege.master;

import local.jiege.master.Gt8MasterController.*;
import static local.jiege.master.Gt8MasterController.*;
import java.util.*;

/** Synthetic data only. Neither profile is a statement about the device. */
public final class MasterProtocolCases {
    private static final Flags NONE = new Flags("off", "off", "off");
    private static final Profile BASE = new Profile("stock", "wm.j1", "professional", "master", true);
    private static final Profile HIGH = new Profile("hp", "wm.u", "professionalFull", "professionalFull", true);
    private static final Snapshot STOCK_ENV = snapshot(NONE, NONE, "stock", STOCK, 1, 1, false);
    private static final Map<String,Object> OLD = Map.of("master_mode_unlock", true,
            "master_active", true, "master_applied", "on", "model_custom_presets", "keep");
    private static Snapshot snapshot(Flags want, Flags have, String config, String feature,
                                     long generation, int matches, boolean locked) {
        return new Snapshot("RMX5200", FIRMWARE, APP, CAMERA, 1402, true, true, locked,
                            matches, want, have, config, UNIT, feature, generation);
    }
    private static void require(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    private static void run(String id, Runnable check) {
        try { check.run(); } catch (RuntimeException | AssertionError e) { throw new AssertionError(id, e); }
        System.out.println("PASS " + id);
    }
    private static final class Fixture {
        long ms = 100;
        final Gt8MasterController c;
        UUID id, sid;
        Fixture() { this(BASE, Marker.CLEAN); }
        Fixture(Profile p, Marker marker) { c = new Gt8MasterController(() -> ms, 1000, p, marker, OLD); }
        void ready() {
            id = c.requestEnable(); require(id != null && c.preflight(id, STOCK_ENV), "preflight");
            require(c.view().state() == State.READY && !c.observe(STOCK_ENV), "no premature work");
        }
        void bind() { ready(); sid = c.opened(id, 1, STOCK_ENV); require(sid != null, "session"); }
        Receipt on() { return onAt(ms, "wm.m0", "master", true); }
        Receipt onAt(long time, String mode, String route, boolean jpg) {
            return new Receipt(id,sid,1,APP,CAMERA,Op.ENABLE,time,true,mode,route,jpg,false);
        }
        void activate() { bind(); require(c.receive(on(), STOCK_ENV) && c.observe(STOCK_ENV), "activate"); }
        void close(long serial) {
            id = c.requestClose(); require(id != null && !c.view().requestedEnabled(), "stop");
            require(c.requestEnable() == null && id.equals(c.requestClose()), "no enable while closing");
            sid = c.opened(id, serial, STOCK_ENV); require(sid != null, "close session");
        }
        Receipt off(String route, boolean drained) {
            return new Receipt(id,sid,1,APP,CAMERA,Op.CLOSE,ms,true,"wm.j1",route,false,drained);
        }
        void debt(Reason r) {
            View v = c.view();
            require(v.state()==State.FAILED && v.reason()==r && !v.requestedEnabled()
                    && v.marker()==Marker.NEEDS_EXIT && !v.canStartPopOrXpan() && c.requestEnable()==null, "unconfirmed exit " + r);
        }
        void stale(Receipt r) {
            View before=c.view(); require(!c.receive(r, null) && before.equals(c.view()), "stale changed state");
        }
    }
    private static void reject(Snapshot s, Reason expected) {
        var c = new Fixture().c;
        require(!c.preflight(c.requestEnable(), s), "must reject");
        View v = c.view(); require(v.state()==State.BLOCKED && !v.requestedEnabled()
                && v.canStartPopOrXpan() && v.reason()==expected, "blocked: " + v);
    }
    private static void flags(boolean pop) {
        var changed = new Flags(pop?"on":"off",pop?"off":"on","off");
        Reason why = pop ? Reason.POP_CONFLICT : Reason.XPAN_CONFLICT;
        reject(snapshot(changed,NONE,"stock",STOCK,1,1,false),why);
        reject(snapshot(NONE,changed,"stock",STOCK,1,1,false),why);
    }
    private static void matrix() {
        // Plan rows A through H × HP, for control decisions only. No photograph is simulated.
        String[] states={"000","001","100","010","110","101","011","111"};
        for(int i=0;i<states.length;i++) for(int h=0;h<=1;h++) {
            String row=states[i]; boolean p=row.charAt(0)=='1', x=row.charAt(1)=='1', m=row.charAt(2)=='1';
            var f=new Flags(p?"on":"off",x?"on":"off",h==1?"on":"off");
            var profile=h==1?HIGH:BASE;
            String config=p?(x?"pop-xpan":"pop"):(x?"xpan":profile.config());
            var s=snapshot(f,f,config,h==1?HP:STOCK,1,1,false);
            var c=new Fixture(profile,Marker.CLEAN).c;
            if(m) c.preflight(c.requestEnable(),s); else c.observe(s);
            State expected=!m?State.OFF:(p||x?State.BLOCKED:State.READY);
            require(c.view().state()==expected && c.view().canStartPopOrXpan()==(expected!=State.READY), "matrix "+i+":"+h);
            System.out.println("MATRIX " + (char)('A'+i) + h + " " + expected);
        }
    }
    public static void main(String[] args) {
        if (args.length==1 && args[0].equals("new-request")) {
            System.out.println(new Fixture().c.requestEnable()); return;
        }
        run("S01",()->{
            var f=new Fixture(); require(f.c.legacy().ignored() && f.c.view().state()==State.OFF
                    && !f.c.view().requestedEnabled() && "keep".equals(OLD.get("model_custom_presets")), "legacy");
            for (Marker m:new Marker[]{null,Marker.NEEDS_EXIT,Marker.UNKNOWN}) new Fixture(BASE,m).debt(Reason.UNCONFIRMED_EXIT);
        });
        run("S02",()->flags(true)); run("S03",()->flags(false));
        run("S04",()->{
            for(String config:new String[]{null,"xpan","pop-xpan","unknown"}) reject(snapshot(NONE,NONE,config,STOCK,1,1,false),Reason.CONFIG);
            reject(snapshot(NONE,NONE,"stock",HP,1,1,false),Reason.CONFIG);
            reject(null,Reason.MISSING_SNAPSHOT);
            var c=new Fixture(null,Marker.CLEAN).c;
            require(!c.preflight(c.requestEnable(),STOCK_ENV) && c.view().reason()==Reason.NO_PROFILE,"unapproved");
        });
        run("S05",()->{
            for(int n:new int[]{0,2}) reject(snapshot(NONE,NONE,"stock",STOCK,1,n,false),Reason.SYMBOLS);
            reject(snapshot(NONE,NONE,"stock",STOCK,1,1,true),Reason.LOCKED);
            for(int j=0;j<4;j++) reject(new Snapshot(j==0?"other":"RMX5200",FIRMWARE,APP,j==1?"other":CAMERA,
                1402,j!=2,j!=3,false,1,NONE,NONE,"stock",UNIT,STOCK,1),
                new Reason[]{Reason.DEVICE,Reason.VERSION,Reason.PERMISSION,Reason.TRANSITION}[j]);
        });
        run("S06",()->{var f=new Fixture();f.ready();f.ms+=120000;require(f.c.view().state()==State.READY,"no timer until open");});
        run("S07",()->{var f=new Fixture();f.bind();f.id=UUID.randomUUID();f.stale(f.on());});
        run("S08",()->{
            var f=new Fixture();f.bind();var old=f.on();f.ms=600;f.sid=f.c.opened(f.id,2,STOCK_ENV);
            require(f.sid!=null && f.c.opened(f.id,1,STOCK_ENV)==null,"serial");
            f.stale(old); f.stale(f.onAt(599,"wm.m0","master",true)); f.stale(f.onAt(601,"wm.m0","master",true));
            f.stale(new Receipt(f.id,f.sid,1,APP,"other",Op.ENABLE,600,true,"wm.m0","master",true,false));
            f.stale(new Receipt(f.id,f.sid,1,APP,CAMERA,Op.CLOSE,600,true,"wm.m0","master",true,false));
            require(f.c.receive(f.on(),STOCK_ENV),"exact lower bound");f.stale(old);
        });
        run("S09",()->{var f=new Fixture();f.activate();require(!f.c.view().canStartPopOrXpan(),"mutual exclusion");});
        run("S10",()->{
            for(String r:new String[]{"professional","professionalFull",null}){
                var f=new Fixture();f.bind();require(!f.c.receive(f.onAt(f.ms,"wm.m0",r,true),STOCK_ENV),"unapproved route");f.debt(Reason.BAD_ROUTE);
            }
            var f=new Fixture();f.bind();require(!f.c.receive(f.onAt(f.ms,"wm.j1","master",true),STOCK_ENV),"wrong mode");f.debt(Reason.BAD_MODE);
            var g=new Fixture();g.bind();require(!g.c.receive(g.onAt(g.ms,"wm.m0","master",false),STOCK_ENV),"jpg");g.debt(Reason.BAD_JPG);
        });
        run("S11",()->{
            var f=new Fixture();f.bind();f.ms=1099;f.sid=f.c.opened(f.id,2,STOCK_ENV);require(f.sid!=null,"rebind");
            f.ms=1100;require(!f.c.receive(f.on(),STOCK_ENV),"deadline not renewed");f.debt(Reason.TIMEOUT);
            var g=new Fixture();g.bind();g.ms=99;g.debt(Reason.CLOCK);
            var h=new Fixture();h.c.requestEnable();h.ms=1100;require(h.c.view().reason()==Reason.TIMEOUT && !h.c.view().requestedEnabled(),"pending");
        });
        run("S12",()->{
            for(boolean bound:new boolean[]{true,false}) {
                var f=new Fixture();if(bound)f.activate();else f.ready();
                var changed=new Flags("off","on","off");f.c.observe(snapshot(changed,NONE,"stock",STOCK,2,1,false));
                require(!f.c.observe(STOCK_ENV) && f.c.view().state()==State.FAILED,"no auto retry after off");
                if(bound) f.debt(Reason.XPAN_CONFLICT);
            }
        });
        run("S13",()->{var f=new Fixture();f.activate();var stale=f.on();f.close(2);f.stale(stale);
            require(f.c.receive(f.off("professional",true),STOCK_ENV) && f.c.view().state()==State.OFF && f.c.view().canStartPopOrXpan(),"close needs no shutter");});
        run("S14",()->{var f=new Fixture();UUID a=f.c.requestEnable();require(a.equals(f.c.requestEnable()),"merge pending");
            require(f.c.preflight(a,STOCK_ENV) && a.equals(f.c.requestEnable()),"merge ready");
            f.c.requestClose();require(!f.c.preflight(a,STOCK_ENV) && f.c.view().state()==State.OFF,"cancel before session");});
        run("S15",()->{var f=new Fixture();f.activate();var old=f.on();f.c.ended(f.sid);f.ms+=5000;
            require(f.c.view().state()==State.READY,"ended");f.sid=f.c.opened(f.id,2,STOCK_ENV);f.stale(old);
            require(f.c.receive(f.on(),STOCK_ENV),"fresh");});
        run("S16",()->{var f=new Fixture();f.ready();f.stale(f.on());f.stale(null);
            var g=new Fixture();g.bind();require(!g.c.receive(g.on(),null),"missing snapshot");g.debt(Reason.MISSING_SNAPSHOT);});
        run("S17",()->{var f=new Fixture();var g=new Fixture();f.bind();g.bind();require(!f.id.equals(g.id),"request reused");g.stale(f.on());});
        run("S18",()->{
            var newer=snapshot(NONE,NONE,"stock",STOCK,3,1,false);var f=new Fixture();f.bind();
            require(!f.c.receive(f.on(),newer),"A-B-A");f.debt(Reason.CHANGED);
            var g=new Fixture();g.activate();g.close(2);g.c.observe(newer);g.debt(Reason.CHANGED);
            var retry=g.c.requestClose();require(g.c.opened(retry,3,STOCK_ENV)==null,"old close generation");g.debt(Reason.CHANGED);
        });
        run("S19",()->{
            var f=new Fixture();f.activate();f.close(2);require(!f.c.receive(f.off("master",true),STOCK_ENV),"close route");f.debt(Reason.BAD_EXIT);
            f.close(3);require(!f.c.receive(f.off("professional",false),STOCK_ENV),"in flight");f.debt(Reason.BAD_EXIT);
            f.c.requestClose();f.ms+=1000;f.debt(Reason.TIMEOUT);f.close(4);
            require(f.c.receive(f.off("professional",true),STOCK_ENV) && f.c.view().firstFailure()==Reason.BAD_EXIT,"first failure preserved");
        });
        matrix();
    }
}
