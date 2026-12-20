import com.h_ide4pda.gamecourier.core.*;

import java.util.*;

/** Steam news: parsing, picking the posts newer than the computer's copy, and BBCode cleanup. */
public class NewsTest {
    static int fails = 0;
    static void check(String what, boolean ok) { if (!ok) fails++; System.out.println((ok ? "PASS " : "FAIL ") + what); }

    public static void main(String[] a) throws Exception {
        String json = "{\"appnews\":{\"appid\":500,\"newsitems\":["
                + "{\"gid\":\"1\",\"title\":\"Summer sale\",\"url\":\"https://x/1\",\"contents\":\"[p]Up to 50% off[/p]\",\"date\":1764100000,\"feedname\":\"steam_community_announcements\",\"tags\":[]},"
                + "{\"gid\":\"2\",\"title\":\"Patch 1.2\",\"url\":\"https://x/2\",\"contents\":\"[img]{STEAM_CLAN_IMAGE}/a/b.png[/img][h2]Fixes[/h2][list][*]Fixed [b]crash[/b] on start[*][PC] Better FPS[/list][url=https://x]Read more[/url] &amp; enjoy\",\"date\":1764200000,\"feedname\":\"steam_community_announcements\",\"tags\":[\"patchnotes\"]},"
                + "{\"gid\":\"3\",\"title\":\"Patch 1.1\",\"url\":\"https://x/3\",\"contents\":\"Old fixes\",\"date\":1763000000,\"feedname\":\"steam_community_announcements\",\"tags\":[\"patchnotes\"]}"
                + "]}}";
        List<SteamNews.Item> all = SteamNews.parse(json);
        check("three posts, newest first", all.size() == 3 && all.get(0).title.equals("Patch 1.2"));
        check("patch notes tag read", all.get(0).patchNotes && !all.get(1).patchNotes);
        String text = all.get(0).text;
        System.out.println(text);
        check("images dropped", !text.contains("STEAM_CLAN_IMAGE") && !text.contains("[img"));
        check("list items become bullets", text.contains("• Fixed crash on start") && text.contains("• [PC] Better FPS"));
        check("link keeps its text, entities decoded", text.contains("Read more & enjoy"));
        check("heading kept as a line", text.startsWith("Fixes\n"));

        // Counter-Strike 2's notes: escaped brackets in headings, and list items whose text is a paragraph closed by [/*]
        String cs2 = SteamNews.clean("[p]\\[ MAPS ][/p][list][*][p]Cache[/p][/*][*][p]Fixed a pixel gap[/p][/*][/list][p]\\[ MISC ][/p][list][*][p]Stability improvements.[/p][/*][/list]");
        System.out.println(cs2);
        check("escaped brackets and [/*] items", cs2.equals("[ MAPS ]\n• Cache\n• Fixed a pixel gap\n\n[ MISC ]\n• Stability improvements."));

        List<SteamNews.Item> since = SteamNews.pick(all, 1764000000L);
        check("after the computer's update: only the newer patch notes, not the sale", since.size() == 1 && since.get(0).title.equals("Patch 1.2"));
        List<SteamNews.Item> noTags = SteamNews.pick(Collections.singletonList(all.get(1)), 1764000000L);
        check("without patch notes the other posts are shown", noTags.size() == 1 && noTags.get(0).title.equals("Summer sale"));
        check("nothing newer: empty", SteamNews.pick(all, 1765000000L).isEmpty());
        check("unknown update time: latest posts", SteamNews.pick(all, 0).size() == 2);
        System.out.println(fails == 0 ? "NEWS TEST PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
