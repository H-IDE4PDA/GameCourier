import com.h_ide4pda.gamecourier.core.*;

import java.nio.file.*;
import java.security.MessageDigest;

public class ChunkTests {
    static final String F = "/home/claude/ref/steamkit/SteamKit2/Tests/Files/";
    static int fails = 0;

    static byte[] hex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String sha1(byte[] d) throws Exception {
        StringBuilder b = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-1").digest(d)) b.append(String.format("%02X", x & 0xFF));
        return b.toString();
    }

    static void check(String file, String key, int size, long crc, String expectSha) throws Exception {
        byte[] data = Files.readAllBytes(Paths.get(F + file));
        try {
            byte[] out = ChunkCodec.process(data, hex(key), size, crc);
            String s = sha1(out);
            boolean ok = s.equalsIgnoreCase(expectSha);
            if (!ok) fails++;
            System.out.println((ok ? "PASS " : "FAIL ") + file + " sha=" + s);
        } catch (Exception e) {
            fails++;
            System.out.println("FAIL " + file + " " + e);
            e.printStackTrace();
        }
    }

    public static void main(String[] a) throws Exception {
        String k440 = "44CE5C5297A415A1A6F69C856037A5A2FDD82CD474FA659EDFB4D59B2ABC55FC";
        check("depot_440_chunk_bac8e2657470b2eb70d6ddcd6c07004be8738697.bin", k440, 544, 2130218374L, "BAC8E2657470B2EB70D6DDCD6C07004BE8738697");
        check("depot_232250_chunk_7b8567d9b3c09295cdbf4978c32b348d8e76c750.bin", "E5F6AED55E9ECE429E56B813FBF6BFE924F3CF72972FDBD0571FFCAD9F2F7DAA", 798, 2894626744L, "7B8567D9B3C09295CDBF4978C32B348D8E76C750");
        check("depot_3441461_chunk_9e72678e305540630a665b93e1463bc3983eb55a.bin", "0102030405060708090A0B0C0D0E0F101112131415161718191A1B1C1D1E1F20", 156, 3753325726L, "9E72678E305540630A665B93E1463BC3983EB55A");
        check("depot_4_chunk_dc036a660987d8f705936d4443fedb5e1d2e5d9b.bin", "57EF98DE5388A84CBD6BA94DCDA36F8BB749177DAABF35212FEFCC098333E4D5", 68887, 649235822L, "DC036A660987D8F705936D4443FEDB5E1D2E5D9B");
        check("depot_1004_chunk_b4e70afde4693284936da1a67758c897a492e1fc.bin", "F21FAA4F29ECEE9D192FC1784D1701376EB87E13521824CEAF0116B10C558A81", 113816, 1759764290L, "B4E70AFDE4693284936DA1A67758C897A492E1FC");
        System.out.println(fails == 0 ? "ALL CHUNK TESTS PASSED" : fails + " FAILED");
        System.exit(fails == 0 ? 0 : 1);
    }
}
