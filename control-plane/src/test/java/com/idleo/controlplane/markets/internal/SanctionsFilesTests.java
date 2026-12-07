package com.idleo.controlplane.markets.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.markets.internal.SanctionsFiles.ListName;
import com.idleo.controlplane.markets.internal.SanctionsFiles.Listed;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Reading each list's official file (ADR 0066), in its own shape; the people here are made up. */
class SanctionsFilesTests {

    private static List<Listed> read(ListName list, String xml) {
        return SanctionsFiles.read(list, new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void ofacsNamesAndAliasesAreReadAndItsShipsArent() {
        assertThat(read(ListName.OFAC_SDN, """
                        <sdnList xmlns="https://sanctionslistservice.ofac.treas.gov/api/PublicationPreview/exports/XML">
                          <sdnEntry><uid>1</uid><firstName>Testo</firstName><lastName>EXAMPLE</lastName>
                            <sdnType>Individual</sdnType>
                            <idList><id><uid>9</uid><idType>Passport</idType></id></idList>
                            <akaList><aka><uid>7</uid><lastName>SAMPLE</lastName><firstName>Testa</firstName></aka></akaList>
                          </sdnEntry>
                          <sdnEntry><uid>2</uid><lastName>EXAMPLE TRADING CO</lastName><sdnType>Entity</sdnType></sdnEntry>
                          <sdnEntry><uid>3</uid><lastName>MV EXAMPLE STAR</lastName><sdnType>Vessel</sdnType></sdnEntry>
                        </sdnList>"""))
                .containsExactly(
                        new Listed("1", "Testo EXAMPLE", true),
                        new Listed("1", "Testa SAMPLE", true),
                        new Listed("2", "EXAMPLE TRADING CO", false));
    }

    @Test
    void theUnsNamePartsAreJoinedAndAnEmptyAliasIsNothing() {
        assertThat(read(ListName.UN, """
                        <CONSOLIDATED_LIST><INDIVIDUALS><INDIVIDUAL><DATAID>5</DATAID><FIRST_NAME>TESTO</FIRST_NAME>
                          <SECOND_NAME>EXAMPLE</SECOND_NAME><REFERENCE_NUMBER>XXi.001</REFERENCE_NUMBER>
                          <INDIVIDUAL_ALIAS><QUALITY/><ALIAS_NAME/></INDIVIDUAL_ALIAS>
                          <INDIVIDUAL_ALIAS><ALIAS_NAME>Testo the Second</ALIAS_NAME></INDIVIDUAL_ALIAS>
                        </INDIVIDUAL></INDIVIDUALS><ENTITIES><ENTITY><FIRST_NAME>EXAMPLE GROUP</FIRST_NAME>
                          <REFERENCE_NUMBER>XXe.001</REFERENCE_NUMBER></ENTITY></ENTITIES></CONSOLIDATED_LIST>"""))
                .containsExactly(
                        new Listed("XXi.001", "TESTO EXAMPLE", true),
                        new Listed("XXi.001", "Testo the Second", true),
                        new Listed("XXe.001", "EXAMPLE GROUP", false));
    }

    @Test
    void theEusWholeNamesAreRead() {
        assertThat(read(ListName.EU, """
                        <export xmlns="http://eu.europa.ec/fpi/fsd/export">
                          <sanctionEntity euReferenceNumber="EU.1.1" logicalId="13"><subjectType code="person"/>
                            <nameAlias wholeName="Testo Example"/><nameAlias wholeName="Testo Example"/>
                            <nameAlias wholeName="T. Example"/></sanctionEntity>
                          <sanctionEntity euReferenceNumber="" logicalId="14"><subjectType code="enterprise"/>
                            <nameAlias wholeName="Example Holdings"/></sanctionEntity>
                        </export>"""))
                .containsExactly(
                        new Listed("EU.1.1", "Testo Example", true),
                        new Listed("EU.1.1", "T. Example", true),
                        new Listed("14", "Example Holdings", false));
    }

    @Test
    void aNameIsComparedWithoutAccentsCasePunctuationOrOrder() {
        assertThat(Sanctions.key("José PÉREZ-García")).isEqualTo(Sanctions.key("Garcia Perez, Jose"));
        assertThat(Sanctions.key("Testo Example")).isNotEqualTo(Sanctions.key("Testo Examples"));
        assertThat(Sanctions.key("Madonna")).as("one word says too little").isEmpty();
    }
}
