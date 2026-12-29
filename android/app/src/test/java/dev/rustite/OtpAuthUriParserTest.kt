package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class OtpAuthUriParserTest {
    @Test fun parsesStandardGoogleStyleTotpUri() {
        val parsed = OtpAuthUriParser.parse(
            "otpauth://totp/Example%3Aalice%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=Example"
        )
        assertEquals("Example", parsed.issuer)
        assertEquals("alice@example.com", parsed.account)
        assertEquals("JBSWY3DPEHPK3PXP", parsed.secretBase32)
        assertEquals("SHA1", parsed.algorithm)
        assertEquals(6, parsed.digits)
        assertEquals(30, parsed.periodSeconds)
    }

    @Test fun parsesOptionalTotpParameters() {
        val parsed = OtpAuthUriParser.parse(
            "otpauth://totp/Service%3Auser?secret=JBSWY3DPEHPK3PXP&issuer=Service&algorithm=SHA512&digits=8&period=45"
        )
        assertEquals("SHA512", parsed.algorithm)
        assertEquals(8, parsed.digits)
        assertEquals(45, parsed.periodSeconds)
    }

    @Test fun rejectsHotpAndConflictingIssuers() {
        assertThrows(IllegalArgumentException::class.java) {
            OtpAuthUriParser.parse("otpauth://hotp/Service:user?secret=JBSWY3DPEHPK3PXP")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OtpAuthUriParser.parse("otpauth://totp/One:user?secret=JBSWY3DPEHPK3PXP&issuer=Two")
        }
    }

    @Test fun rejectsDuplicateAndUnsupportedParameters() {
        assertThrows(IllegalArgumentException::class.java) {
            OtpAuthUriParser.parse("otpauth://totp/Service:user?secret=JBSWY3DPEHPK3PXP&secret=JBSWY3DPEHPK3PXP&issuer=Service")
        }
        assertThrows(IllegalArgumentException::class.java) {
            OtpAuthUriParser.parse("otpauth://totp/Service:user?secret=JBSWY3DPEHPK3PXP&issuer=Service&algorithm=MD5")
        }
    }
}
