package cn.csu.zhixue.checkin;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class CheckinApiTest {
    @Test public void matchesDesEcbPkcs7RequestFormat() throws Exception {
        assertEquals("d1922be5a1adbcda", CheckinApi.encryptDes("{\"a\":1}",
                "abcdefghABCDEFGH"));
    }

    @Test public void leavesCoordinatesOutsideChinaUnchanged() {
        double[] point = LocationSource.wgs84ToGcj02(10.5, 70.2);
        assertEquals(10.5, point[0], 0);
        assertEquals(70.2, point[1], 0);
    }
}
