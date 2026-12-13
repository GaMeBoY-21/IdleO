package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.identity.internal.UsernameRules.Verdict;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What a username may be (ADR 0077): one test per rule of its form and of identity/reserved-usernames.txt. */
class UsernameRulesTests {

    @ParameterizedTest
    @ValueSource(strings = {"asha", "gpu_ravi", "nikki.k", "nikki_21", "r2d2", "abc", "a1b2c3_d4e5", "Asha"})
    void aNameOfTheRightFormIsAllowed(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.ALLOWED);
    }

    @ParameterizedTest
    @CsvSource({"Asha,asha", "  GPU_Ravi ,gpu_ravi", "NIKKI.K,nikki.k"})
    void itIsKeptLowercaseWithoutTheSpacesAround(String typed, String stored) {
        assertThat(UsernameRules.normalise(typed)).isEqualTo(stored);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ab", "a", ""})
    void threeCharactersAtLeast(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.TOO_SHORT);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abcdefghijklmnopqrstu", "a_very_long_username_indeed"})
    void twentyCharactersAtMost(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.TOO_LONG);
    }

    @ParameterizedTest
    // Cyrillic а, Greek ο, the Kelvin sign (which Java would lowercase to a plain k), an accented e, and a space.
    @ValueSource(strings = {"аsha", "rοot_ravi", "Kiran", "renée", "ravi kumar"})
    void onlyAsciiSoNoLookAlikePassesForSomeone(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.NOT_ASCII);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1ravi", "_ravi", ".ravi", "9876"})
    void itStartsWithALetter(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.BAD_START);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ravi-k", "ravi!", "ravi@x", "ravi+1", "ravi$"})
    void onlyLettersDigitsDotsAndUnderscores(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.BAD_CHARACTERS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ravi__k", "ravi..k", "ravi._k", "ravi_", "ravi."})
    void aDotOrUnderscoreOnlyBetweenCharactersOneAtATime(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.BAD_SEPARATORS);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "ravi9876543210",
                "r98765_43210",
                "ravi12345678",
                "ravi.gmail.com",
                "asha_yahoo",
                "ravi_upi",
                "paytm_ravi",
                "gpayravi",
                "ravi_whatsapp",
                "telegram_ravi",
                "insta_ravi"
            })
    void neverAContactDetailOrAWayToPayOrTalkElsewhere(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.CONTACT_DETAILS);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"idleo", "idleo_help", "the.idleo.team", "id1eo", "admin", "adm1n", "admin_ravi", "sysadmin42"})
    void ourOwnNamesAnywhereInIt(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"official", "the_official", "moderator", "grievance_cell"})
    void officialSoundingNamesAnywhereInIt(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"support", "support24", "supp0rt", "support_team", "supportteam", "teamsupport", "billing"})
    void staffWordsAsTheWholeNameAPartOrItsStartOrEnd(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"help", "help_desk", "ravi.bot", "root", "r00t", "security", "staff", "system"})
    void shortStaffWordsAsTheWholeNameOrAPart(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"helpful", "accountant", "trusty_ravi", "botany", "rooted"})
    void ordinaryWordsThatHoldAShortStaffWordPass(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"app", "host", "api", "www", "docs", "sign", "messages", "deleted", "anonymous", "test1"})
    void theSitesAndRoutesOwnWords(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"apple", "hosting_ravi", "apiary", "docsity"})
    void aRouteWordInsideALongerNamePasses(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.ALLOWED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bastard_ravi", "chutiya", "chut1ya", "bhenchod99", "the.shit", "fuck", "porn_king"})
    void obsceneWords(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.RESERVED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"classic", "scunthorpe", "dickens", "kshitij", "cockpit", "therapist", "lodash_fan"})
    void aShortObsceneWordInsideAnOrdinaryOnePasses(String name) {
        assertThat(UsernameRules.judge(name)).isEqualTo(Verdict.ALLOWED);
    }

    @ParameterizedTest
    @CsvSource({"adm1n,admin", "supp0rt,support", "s3cur1ty,security", "support24,support"})
    void digitsAreReadAsTheLettersTheyStandFor(String piece, String reading) {
        assertThat(UsernameRules.readings(piece)).contains(reading);
    }
}
