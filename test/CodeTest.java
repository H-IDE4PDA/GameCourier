import com.h_ide4pda.gamecourier.core.EpicApi;
public class CodeTest { public static void main(String[] a) {
  String[][] cases = {
    {"\"{\\\"warning\\\":\\\"Do not share this code with any 3rd party service. It allows full access to your Epic account.\\\",\\\"redirectUrl\\\":\\\"https://localhost/launcher/authorized?code=0123456789abcdef0123456789abcdef\\\",\\\"authorizationCode\\\":\\\"0123456789abcdef0123456789abcdef\\\",\\\"exchangeCode\\\":null,\\\"sid\\\":null}\"", "0123456789abcdef0123456789abcdef"},
    {"{\"warning\":\"x\",\"authorizationCode\":\"aabbccddeeff00112233445566778899\",\"sid\":null}", "aabbccddeeff00112233445566778899"},
    {"  aabbccddeeff00112233445566778899  ", "aabbccddeeff00112233445566778899"},
    {"{\"authorizationCode\":null}", null},
    {"\"\"", null}};
  int f=0; for (String[] c : cases) { String r = EpicApi.extractCode(c[0]); boolean ok = (r==null? c[1]==null : r.equals(c[1])); if(!ok) f++; System.out.println((ok?"PASS ":"FAIL ")+r); }
  System.out.println(f==0?"CODE PASSED":"CODE FAILED");
}}
