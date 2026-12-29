package labs.magi.mobilemcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpExtractTest {
    @Test fun chineseSmsCode() {
        assertEquals("482913", OtpExtract.extract("【银行】您的验证码是482913，5分钟内有效，请勿泄露。"))
    }
    @Test fun englishCode() {
        assertEquals("739201", OtpExtract.extract("Your verification code is 739201. Do not share it."))
    }
    @Test fun noKeywordNoForward() {
        assertNull(OtpExtract.extract("订单 482913 已发货，预计明天送达"))
    }
    @Test fun ambiguousCodesRejected() {
        assertNull(OtpExtract.extract("验证码 123456，备用码 654321"))
    }
    @Test fun phoneNumberNotCode() {
        assertNull(OtpExtract.extract("验证码已发送至 13800138000，请查收"))
    }
    @Test fun fourDigitCode() {
        assertEquals("8812", OtpExtract.extract("登录校验码：8812"))
    }
}
