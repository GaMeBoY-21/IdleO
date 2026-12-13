package com.idleo.controlplane.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.identity.ContactHandles.Kind;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What renters and hosts can't pass each other (ADR 0073): one test per pattern, and what must pass. */
class ContactHandlesTests {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "call 9876543210",
                "my number is 98765 43210",
                "+91-98765-43210",
                "+91 (987) 654 3210",
                "080 2345 6789 office",
                "98.76.54.32.10",
                "9876_543_210"
            })
    void phoneNumbers(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.PHONE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "nine eight seven six five four three two one zero",
                "nine eight seven six, five four three two one oh"
            })
    void phoneNumbersSpelledOut(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.PHONE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "mail ravi.k@gmail.com",
                "RAVI@Example.CO.IN",
                "ravi [at] gmail [dot] com",
                "ravi(at)gmail(dot)com",
                "ravi at gmail dot com",
                "find me on gmail: ravi.k"
            })
    void emailAddresses(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.EMAIL);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pay 98765@ybl", "ravi@okaxis", "ravi.k@paytm please", "my upi is ravi", "upi://pay?pa=x"})
    void upiIds(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.UPI);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "send it on paytm",
                "PhonePe me",
                "gpay 500 and I'll run it",
                "google pay works",
                "paypal.me/ravi",
                "my bank account is",
                "IFSC SBIN0001234",
                "send usdt"
            })
    void otherWaysToBePaid(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.PAYMENT);
    }

    @org.junit.jupiter.api.Test
    void aCryptoWalletsAddress() {
        assertThat(ContactHandles.found("to 0x52908400098527886E0F7030069857D2E4169EE7"))
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "whatsapp me",
                "message me on WhatsApp",
                "wa.me/919876",
                "t.me/ravi",
                "join my telegram",
                "add me on insta",
                "discord.gg/abc",
                "my discord is ravi",
                "snapchat?"
            })
    void waysToTalkInAnotherApp(String text) {
        assertThat(ContactHandles.find(text)).contains(Kind.MESSAGING_APP);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "The job finished in 12 minutes, thanks!",
                "Can you run it again at 10:30 on 2026-12-14?",
                "pip install torch==2.5.1 failed",
                "I'll be at work. Then home.",
                "Epoch 3/10, loss 0.0213",
                "image@sha256:abcdef0123456789",
                "Use @gpu_ravi's laptop next time",
                "see https://huggingface.co/meta-llama",
                "it costs ₹1,20,000 a year",
                "my cupid model is done",
                "the instance has 16 GB"
            })
    void ordinaryWordsPass(String text) {
        assertThat(ContactHandles.find(text)).isEmpty();
    }
}
