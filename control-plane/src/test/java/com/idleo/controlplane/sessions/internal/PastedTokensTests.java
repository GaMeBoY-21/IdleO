package com.idleo.controlplane.sessions.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What counts as a pasted token (ADR 0088): the shapes their makers reserve, and no ordinary command. */
class PastedTokensTests {

    /** Made up here, in pieces, so nothing that scans for leaked tokens takes this file for one. */
    private static String made(String prefix, int length) {
        return prefix + "aB3".repeat(length).substring(0, length);
    }

    @Test
    void aTokenIsCaughtWhereverItIsTyped() {
        for (var token : new String[] {
            made("hf_", 34),
            made("ghp_", 36),
            made("gho_", 36),
            made("github_pat_", 60),
            "AKIA" + "Q".repeat(16),
            "ASIA" + "7".repeat(16),
            made("sk-", 40),
            "sk-proj-" + made("", 40),
            "sk-ant-api03-" + made("", 40),
            "idleo_" + "a".repeat(52)
        }) {
            for (var typed : new String[] {
                token,
                "HF_TOKEN=" + token + " python train.py",
                "python train.py --token=" + token,
                "curl -H 'Authorization: Bearer " + token + "' x",
                "git clone https://user:" + token + "@github.com/a/b"
            }) {
                assertThat(PastedTokens.in(typed)).as(typed).isTrue();
            }
        }
    }

    @Test
    void anOrdinaryCommandIsNot() {
        for (var typed : new String[] {
            "pip install hf_transfer && HF_HUB_ENABLE_HF_TRANSFER=1 python train.py",
            "python train.py --token \"$HF_TOKEN\"",
            "pip install sk-learn sk-video-something-with-a-long-name-in-it",
            "python task-Classification-2026-with-a-long-Name.py",
            "echo hf_... ghp_xxx sk-",
            "python -m AKIAlike",
            "sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        }) {
            assertThat(PastedTokens.in(typed)).as(typed).isFalse();
        }
    }
}
