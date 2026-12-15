// Test-only interoperability probe. Not a production verifier or wire contract.
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
public class AuthProbe {
  static final long NOW=1797206400L;
  static boolean verify(String raw,ECKey key) {
    try {
      SignedJWT t=SignedJWT.parse(raw);
      if (!t.getHeader().toJSONObject().keySet().equals(new HashSet<>(Arrays.asList("alg","kid","typ")))) return false;
      if (!JWSAlgorithm.ES256.equals(t.getHeader().getAlgorithm()) || !"test-key".equals(t.getHeader().getKeyID()) || !"jianqu-lease-test+jwt".equals(String.valueOf(t.getHeader().getType()))) return false;
      if (!t.verify(new ECDSAVerifier(key))) return false;
      JWTClaimsSet c=t.getJWTClaimsSet();
      if (!"bcm-test".equals(c.getIssuer()) || !Collections.singletonList("jianqu-home-test").equals(c.getAudience()) || !"device-test".equals(c.getSubject()) || !"install-test".equals(c.getStringClaim("installationId")) || !"TEST".equals(c.getStringClaim("environment"))) return false;
      long i=c.getIssueTime().getTime()/1000,e=c.getExpirationTime().getTime()/1000,lease=c.getLongClaim("leaseEnd");
      return i<=NOW && e>NOW && e>i && e-i<=86400 && e<=lease && c.getLongClaim("revision")>=8;
    } catch(Exception ex) { return false; }
  }
  // Experiment only: a verified fresh response anchors to request start.
  // Never re-anchor a cached license; persist boot identity and original anchor together.
  static boolean live(long boot,long storedBoot,long start,long now,long span) {
    return boot>=0 && boot==storedBoot && start>=0 && now>=start && span>0 && span<=86400000L && now-start<span;
  }
  static void check(String name,boolean actual,boolean expected) {
    if(actual!=expected) throw new AssertionError(name+" expected="+expected+" got="+actual);
    System.out.println("PASS "+name);
  }
  public static void main(String[] args) throws Exception {
    Path p=Paths.get(args[0]);
    ECKey key=ECKey.parse(new String(Files.readAllBytes(p.resolve("public.jwk")),StandardCharsets.UTF_8));
    for(String line:Files.readAllLines(p.resolve("vectors.tsv"),StandardCharsets.UTF_8)) {
      String[] fields=line.split("\t"); check(fields[0],verify(fields[2],key),Boolean.parseBoolean(fields[1]));
    }
    check("same-boot-after-75s",live(7,7,1000,77000,86400000),true);
    check("same-boot-near-expiry",live(7,7,1000,86400999,86400000),true);
    check("exact-expiry",live(7,7,1000,86401000,86400000),false);
    check("short-lease-limit",live(7,7,1000,61000,60000),false);
    check("different-boot",live(8,7,1000,100000,86400000),false);
    check("unknown-boot",live(-1,-1,1000,77000,86400000),false);
    check("elapsed-regression",live(7,7,1000,999,86400000),false);
    check("over-24h",live(7,7,1000,77000,86400001),false);
  }
}

