/** The most common passwords of ten characters and more, India's among them (ADR 0084): lowercase, as they're compared. */
export const COMMON: ReadonlySet<string> = new Set(
  (
    "0123456789 0147258369 0987654321 1029384756 1122334455 1231231231 123123123123 " +
    "1234512345 1234554321 1234567890 12345678901 1234567891 12345678910 123456789a " +
    "123456789q 123456qwerty 1234qwerty 1472583690 1q2w3e4r5t 1q2w3e4r5t6y 1qaz2wsx3edc " +
    "7894561230 9876543210 a123456789 aaaaaaaaaa abc1234567 abcd123456 abcd@12345 " +
    "abcd@123456 abcde12345 abcdefghij abcdefghijk abcdefghijklm admin12345 admin123456 " +
    "admin@1234 admin@12345 administrator asdfghjkl1 asdfghjkl123 asdfghjkl; asdfghjklzxcvbnm " +
    "baseball123 batman1234 bharat1234 changeme123 charlie123 chelsea123 computer123 " +
    "cricket123 dragon1234 facebook123 football123 google1234 idleo12345 idleo123456 " +
    "idleo@1234 iloveindia iloveyou12 iloveyou123 iloveyou1234 iloveyou143 india12345 " +
    "india@1234 india@12345 indian1234 internet123 jaishriram jordan1234 krishna123 " +
    "krishna1234 letmein123 letmein1234 liverpool1 master1234 michael123 minecraft1 " +
    "monkey1234 mumbai1234 mypassword mypassword1 mypassword123 newpassword newpassword1 " +
    "newpassword123 omnamahshivaya omsairam123 p@ssw0rd12 p@ssw0rd123 p@ssword123 pass123456 " +
    "pass@12345 pass@123456 passw0rd123 password!1 password01 password11 " +
    "password12 password123 password1234 password12345 password123456 password2023 password2024 " +
    "password2025 password2026 password@1 password@12 password@123 password@1234 passwordpassword " +
    "pokemon123 princess123 q123456789 q1w2e3r4t5 q1w2e3r4t5y6 qazwsxedcrfv qwerty123! " +
    "qwerty1234 qwerty12345 qwerty123456 qwerty@123 qwerty@1234 qwertyuiop qwertyuiop1 " +
    "qwertyuiop123 sairam1234 samsung123 shadow1234 shreeganesh starwars123 sunshine123 " +
    "superman123 trustno1234 welcome123 welcome1234 welcome@123 welcome@1234 zaq12wsxcde3 " +
    "zxcvbnm123 zxcvbnm1234 "
  )
    .trim()
    .split(" "),
);
