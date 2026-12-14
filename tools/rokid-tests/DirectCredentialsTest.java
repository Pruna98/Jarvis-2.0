import dev.rokidbridge.DirectCredentials;
import dev.rokidbridge.Wire;

public class DirectCredentialsTest {
    private static void require(boolean value,String reason) {
        if(!value)throw new AssertionError(reason);
    }
    public static void main(String[] args) {
        String code="AAECAwQFBgcICQoLDA0ODw";
        DirectCredentials phone=DirectCredentials.forCode(code);
        DirectCredentials glasses=DirectCredentials.forCode(" "+code+" ");
        require(phone.ssid.equals(glasses.ssid) && phone.password.equals(glasses.password),
            "phone and glasses disagree");
        require(phone.ssid.matches("DIRECT-RM-[0-9a-f]{10}"),"invalid Android Wi-Fi Direct SSID");
        require(phone.password.matches("[a-zA-Z0-9_-]{43}"),"invalid Android Wi-Fi Direct passphrase");
        require(phone.ssid.equals("DIRECT-RM-7afffcd750") && phone.password.equals("rPXgnl4_VFP0q-aEL1Uubid7d0MvOBLB8yzQ89dq9xM"),"test vector mismatch");
        DirectCredentials changed=DirectCredentials.forCode("AQECAwQFBgcICQoLDA0ODw");
        require(!phone.ssid.equals(changed.ssid) && !phone.password.equals(changed.password),"key rotation");
        require(!phone.password.contains(code),"do not transmit the raw code as a Wi-Fi password");
        try {DirectCredentials.forCode("incorrect");throw new AssertionError("bad code accepted");}
        catch(IllegalArgumentException expected){}
        System.out.println("PASS: matching phone/glasses Wi-Fi Direct credentials, independent test vector, key rotation, invalid pairing rejection");
    }
}
