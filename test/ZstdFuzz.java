import com.h_ide4pda.gamecourier.core.Zstd;
import java.nio.file.*; import java.util.*;
public class ZstdFuzz { public static void main(String[] a) throws Exception {
  int ok=0, bad=0; java.io.File[] fs = new java.io.File("/tmp/zt").listFiles();
  Arrays.sort(fs);
  for (java.io.File f : fs) { if (!f.getName().endsWith(".zst")) continue;
    byte[] c = Files.readAllBytes(f.toPath()); byte[] r = Files.readAllBytes(Paths.get(f.getPath().replace(".zst",".raw")));
    try { byte[] out = new byte[r.length]; int n = Zstd.decompress(c,0,c.length,out);
      if (n==r.length && Arrays.equals(out,r)) ok++; else { bad++; System.out.println("MISMATCH "+f.getName()+" n="+n); }
    } catch (Exception e) { bad++; System.out.println("ERR "+f.getName()+" "+e); }
  }
  System.out.println("zstd ok="+ok+" bad="+bad);
}}
