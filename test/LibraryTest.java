import com.h_ide4pda.gamecourier.core.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Depot choice on app data shaped like EVERSPACE 2 (AppID 1128920): Windows, macOS, a Steam Deck copy, DLC. */
public class LibraryTest {
    static int fails = 0;
    static void check(String what, boolean ok) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + what); }

    public static void main(String[] a) throws Exception {
        String vdf = "\"1128920\" {\n"
                + " \"common\" { \"name\" \"EVERSPACE 2\" \"languages\" { \"english\" \"1\" \"russian\" \"1\" } }\n"
                + " \"config\" { \"installdir\" \"EVERSPACE 2\" }\n"
                + " \"depots\" {\n"
                + "  \"1128921\" { \"config\" { \"oslist\" \"windows\" \"osarch\" \"64\" } \"manifests\" { \"public\" { \"gid\" \"111\" \"size\" \"32700000000\" } } }\n"
                + "  \"1128922\" { \"config\" { \"oslist\" \"macos\" \"osarch\" \"64\" } \"manifests\" { \"public\" { \"gid\" \"222\" \"size\" \"33100000000\" } } }\n"
                + "  \"1128923\" { \"config\" { \"oslist\" \"windows\" \"osarch\" \"64\" \"steamdeck\" \"1\" } \"manifests\" { \"public\" { \"gid\" \"333\" \"size\" \"32700000000\" } } }\n"
                + "  \"2873470\" { \"config\" { \"oslist\" \"windows\" } \"dlcappid\" \"2873470\" \"manifests\" { \"public\" { \"gid\" \"444\" \"size\" \"7600000000\" } } }\n"
                + "  \"2873471\" { \"config\" { \"oslist\" \"macos\" } \"dlcappid\" \"2873470\" \"manifests\" { \"public\" { \"gid\" \"555\" \"size\" \"8000000000\" } } }\n"
                + "  \"branches\" { \"public\" { \"buildid\" \"25503461\" } }\n"
                + " }\n"
                + "}\n";
        KV info = KV.parseText(vdf.getBytes(StandardCharsets.UTF_8));
        Set<Integer> apps = new HashSet<>(Arrays.asList(1128920, 2873470));
        Set<Integer> depots = new HashSet<>(Arrays.asList(1128921, 1128922, 1128923, 2873470, 2873471));
        Library.AppDetails app = Library.parseDetails(1128920, info, apps, depots);
        List<Integer> ids = new ArrayList<>();
        for (Library.Depot d : Library.select(app, "russian", true)) ids.add(d.depotId);
        check("full download takes Windows content and DLC, not the Steam Deck copy: " + ids, ids.equals(Arrays.asList(1128921, 2873470)));

        // the computer has the content and the DLC installed: no new depots, the same build is up to date
        String acf = "\"AppState\" { \"appid\" \"1128920\" \"name\" \"EVERSPACE 2\" \"installdir\" \"EVERSPACE 2\" \"buildid\" \"25503461\""
                + " \"StateFlags\" \"4\" \"UserConfig\" { \"language\" \"russian\" } \"InstalledDepots\" {"
                + " \"1128921\" { \"manifest\" \"111\" \"size\" \"32700000000\" }"
                + " \"2873470\" { \"manifest\" \"444\" \"size\" \"7600000000\" \"dlcappid\" \"2873470\" } } }";
        SteamPatch.Installed in = SteamPatch.parseAcf(acf.getBytes(StandardCharsets.UTF_8));
        List<Library.Depot> t = SteamPatch.targets(app, in);
        List<Integer> tids = new ArrayList<>();
        for (Library.Depot d : t) tids.add(d.depotId);
        check("update targets are the installed depots only: " + tids, tids.equals(Arrays.asList(1128921, 2873470)));
        check("same build is up to date", SteamPatch.upToDate(app, in, t));
        System.out.println(fails == 0 ? "LIBRARY TEST PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
