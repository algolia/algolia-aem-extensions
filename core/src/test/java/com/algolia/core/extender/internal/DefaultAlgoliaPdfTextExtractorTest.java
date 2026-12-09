package com.algolia.core.extender.internal;

import com.adobe.granite.crypto.CryptoSupport;
import com.algolia.connector.core.AlgoliaExceptionHandler;
import com.algolia.connector.core.PdfTextExtractor;
import com.algolia.connector.core.domain.AlgoliaRecord;
import com.algolia.connector.core.domain.AlgoliaRequest;
import com.algolia.connector.core.extender.ExtenderSettings;
import com.algolia.connector.core.util.AlgoliaUtil;
import com.day.cq.dam.api.Asset;
import org.apache.sling.api.resource.ResourceResolverFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.algolia.core.extender.internal.DefaultAlgoliaPdfTextExtractor.MIME_TYPE_PDF;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Test cases for {@link DefaultAlgoliaPdfTextExtractor}
 *
 * @author Rakesh.Kumar
 */
@ExtendWith(MockitoExtension.class)
public class DefaultAlgoliaPdfTextExtractorTest {

    private static final int ALGOLIA_WORDS_LIMIT = 900;

    @Mock
    private PdfTextExtractor pdfTextExtractor;

    @Mock
    private AlgoliaRequest request;

    @Mock
    private Asset asset;

    @Mock
    private DefaultAlgoliaPdfTextExtractor.Config config;

    @Mock
    private AlgoliaExceptionHandler exceptionHandler;

    @Mock
    private ResourceResolverFactory resolverFactory;

    @Mock
    private CryptoSupport cryptoSupport;

    private AlgoliaRecord algoliaRecord;

    private List<AlgoliaRecord> records;

    private DefaultAlgoliaPdfTextExtractor algoliaPdfTextExtractor;

    @BeforeEach
    void setup() {
        when(this.config.word_size_limit()).thenReturn(ALGOLIA_WORDS_LIMIT);
        when(this.config.split_text_threshold_chars()).thenReturn(DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT);
        // Pass null enricher so existing tests exercise only the text-extraction path
        this.algoliaPdfTextExtractor = new DefaultAlgoliaPdfTextExtractor(
                this.resolverFactory, this.pdfTextExtractor, this.cryptoSupport, null, this.config, null);
        this.records = new ArrayList<>();
        this.algoliaRecord = spy(new AlgoliaRecord("/content/dam/a/b.pdf"));
        this.records.add(this.algoliaRecord);
    }

    @Test
    void testAugmentAlgoliaRequestWhenMimeTypeIsNotPdf() {
        this.algoliaPdfTextExtractor.augmentAlgoliaRequest(this.request, this.asset);
        verifyNoInteractions(this.algoliaRecord);
    }

    @Test
    void testAugmentAlgoliaRequestWhenMimeTypeIsPdf() {
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn("This is a text from PDF!!");
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.request.getAlgoliaRecords()).thenReturn(this.records);
        this.algoliaPdfTextExtractor.augmentAlgoliaRequest(this.request, this.asset);
        verify(this.algoliaRecord).addAttribute(any(), any());
    }

    @Test
    void testAuthorSettingsControlTheAttributeNameWordLimitAndRecordSplit() {
        ExtenderSettings settings = new ExtenderSettings(Map.of(
                "wordSizeLimit", "2",
                "attributeName", "body",
                "attributePrefix", "doc_",
                "splitOversizedRecords", "false"
        ), List.of());
        when(this.request.getExtenderSettings()).thenReturn(settings);
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn("one two three");
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.request.getAlgoliaRecords()).thenReturn(this.records);

        this.algoliaPdfTextExtractor.augmentAlgoliaRequest(this.request, this.asset);

        assertEquals("one two", this.algoliaRecord.get("doc_body1"));
        assertEquals("three", this.algoliaRecord.get("doc_body2"));
        assertNull(this.algoliaRecord.get("pdfText"));
        verify(this.request, never()).addRecord(any());
    }

    @Test
    void testSplitRecordsKeepChunkOrderPastTenChunks() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            text.append("chunk").append(i).append(' ').append("x".repeat(1000)).append(' ');
        }
        AlgoliaRequest realRequest = new AlgoliaRequest("/content/dam/a/b.pdf", null);
        AlgoliaRecord record = new AlgoliaRecord("/content/dam/a/b.pdf");
        realRequest.addRecord(record);
        realRequest.setExtenderSettings(new ExtenderSettings(Map.of("wordSizeLimit", "2"), List.of()));
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn(text.toString().trim());
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.asset.getPath()).thenReturn("/content/dam/a/b.pdf");

        try (MockedStatic<AlgoliaUtil> ignored = mockStatic(AlgoliaUtil.class)) {
            this.algoliaPdfTextExtractor.augmentAlgoliaRequest(realRequest, this.asset);
        }

        List<AlgoliaRecord> split = realRequest.getAlgoliaRecords();
        assertEquals(12, split.size());
        assertEquals(1, realRequest.getRetainedRecords().size());
        assertEquals("/content/dam/a/b.pdf", realRequest.getRetainedRecords().get(0).getObjectID());
        for (int i = 0; i < 12; i++) {
            assertEquals("/content/dam/a/b.pdf_" + i, split.get(i).getObjectID());
            assertTrue(((String) split.get(i).get("pdfText")).startsWith("chunk" + i + " "));
            assertEquals("/content/dam/a/b.pdf", split.get(i).get("path"));
        }
    }

    @Test
    void splitCountIsStoredForTheIndexTheRequestWritesTo() {
        for (boolean preview : new boolean[]{false, true}) {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < 3; i++) {
                text.append("chunk").append(i).append(' ').append("x".repeat(4000)).append(' ');
            }
            AlgoliaRequest realRequest = new AlgoliaRequest("/content/dam/a/b.pdf", null);
            realRequest.setPreview(preview);
            realRequest.addRecord(new AlgoliaRecord("/content/dam/a/b.pdf"));
            realRequest.setExtenderSettings(new ExtenderSettings(Map.of("wordSizeLimit", "2"), List.of()));
            when(this.pdfTextExtractor.extractText(this.asset)).thenReturn(text.toString().trim());
            when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
            when(this.asset.getPath()).thenReturn("/content/dam/a/b.pdf");

            try (MockedStatic<AlgoliaUtil> util = mockStatic(AlgoliaUtil.class)) {
                this.algoliaPdfTextExtractor.augmentAlgoliaRequest(realRequest, this.asset);

                util.verify(() -> AlgoliaUtil.handleSplitRecordCount(3, "/content/dam/a/b.pdf",
                        AlgoliaExceptionHandler.SplitRecordAction.ADD, preview, this.resolverFactory));
            }
        }
    }

    @Test
    void splitRecordsKeepAttributesWrittenBeforeTheSplit() {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            text.append("chunk").append(i).append(' ').append("x".repeat(4000)).append(' ');
        }
        AlgoliaRequest realRequest = new AlgoliaRequest("/content/dam/a/b.pdf", null);
        AlgoliaRecord record = new AlgoliaRecord("/content/dam/a/b.pdf");
        record.addAttribute("tagClassification", "Technical Data Sheet");
        record.addAttribute("tagTopics", List.of("Urethane"));
        realRequest.addRecord(record);
        realRequest.setExtenderSettings(new ExtenderSettings(Map.of("wordSizeLimit", "2"), List.of()));
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn(text.toString().trim());
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.asset.getPath()).thenReturn("/content/dam/a/b.pdf");

        try (MockedStatic<AlgoliaUtil> ignored = mockStatic(AlgoliaUtil.class)) {
            this.algoliaPdfTextExtractor.augmentAlgoliaRequest(realRequest, this.asset);
        }

        assertEquals(3, realRequest.getAlgoliaRecords().size());
        for (int i = 0; i < 3; i++) {
            AlgoliaRecord split = realRequest.getAlgoliaRecords().get(i);
            assertEquals("/content/dam/a/b.pdf_" + i, split.getObjectID());
            assertEquals("Technical Data Sheet", split.get("tagClassification"));
            assertEquals(List.of("Urethane"), split.get("tagTopics"));
            assertNull(split.get("pdfText1"));
            assertTrue(((String) split.get("pdfText")).startsWith("chunk" + i + " "));
        }
    }

    @Test
    void lowerSplitThresholdSplitsShorterText() {
        String word = "x".repeat(1200);
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn(word + " " + word);
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.asset.getPath()).thenReturn("/content/dam/a/b.pdf");

        AlgoliaRequest unsplit = this.extractWithThreshold(DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT);
        assertEquals(1, unsplit.getAlgoliaRecords().size());
        assertTrue(unsplit.getRetainedRecords().isEmpty());

        AlgoliaRequest split = this.extractWithThreshold(1024);
        assertEquals(2, split.getAlgoliaRecords().size());
        assertEquals("/content/dam/a/b.pdf_0", split.getAlgoliaRecords().get(0).getObjectID());
        assertEquals("/content/dam/a/b.pdf_1", split.getAlgoliaRecords().get(1).getObjectID());
    }

    @Test
    void splitHelpTextShowsTheConfiguredThreshold() {
        when(this.config.split_text_threshold_chars()).thenReturn(4096);
        DefaultAlgoliaPdfTextExtractor extractor = new DefaultAlgoliaPdfTextExtractor(
                this.resolverFactory, this.pdfTextExtractor, this.cryptoSupport, null, this.config, null);

        String helpText = extractor.getConfigFields().stream()
                .filter(field -> "splitOversizedRecords".equals(field.getName()))
                .findFirst().orElseThrow().getHelpText();
        assertTrue(helpText.contains("longer than 4096 characters"), helpText);
    }

    private AlgoliaRequest extractWithThreshold(int threshold) {
        when(this.config.split_text_threshold_chars()).thenReturn(threshold);
        DefaultAlgoliaPdfTextExtractor extractor = new DefaultAlgoliaPdfTextExtractor(
                this.resolverFactory, this.pdfTextExtractor, this.cryptoSupport, null, this.config, null);
        AlgoliaRequest request = new AlgoliaRequest("/content/dam/a/b.pdf", null);
        request.addRecord(new AlgoliaRecord("/content/dam/a/b.pdf"));
        request.setExtenderSettings(new ExtenderSettings(Map.of("wordSizeLimit", "1"), List.of()));
        try (MockedStatic<AlgoliaUtil> ignored = mockStatic(AlgoliaUtil.class)) {
            extractor.augmentAlgoliaRequest(request, this.asset);
        }
        return request;
    }

    @Test
    void testBlankWordLimitUsesOsgiValueAndReservedNameFallsBack() {
        ExtenderSettings settings = new ExtenderSettings(Map.of(
                "wordSizeLimit", "",
                "attributeName", "path"
        ), List.of());
        this.algoliaRecord.addAttribute("path", "/content/dam/a/b.pdf");
        when(this.request.getExtenderSettings()).thenReturn(settings);
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn("one two three");
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        when(this.request.getAlgoliaRecords()).thenReturn(this.records);

        this.algoliaPdfTextExtractor.augmentAlgoliaRequest(this.request, this.asset);

        assertEquals("one two three", this.algoliaRecord.get("pdfText"));
        assertEquals("/content/dam/a/b.pdf", this.algoliaRecord.get("path"));
    }

    // ==================== When the text is split, and into how many records ====================

    private static final String PDF_PATH = "/content/dam/a/b.pdf";

    /** Counts written to the asset by the extractor, as {@code <count>:<preview>}. */
    private final List<String> countWrites = new ArrayList<>();

    /** {@code n} words of 1,500 characters each, so the text is over the default 10,240 character threshold from 7 words. */
    private static String words(int n) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < n; i++) {
            text.append('w').append(i).append("x".repeat(1500)).append(' ');
        }
        return text.toString().trim();
    }

    private AlgoliaRequest extract(String text, int threshold, Map<String, String> settings, boolean preview) {
        when(this.config.split_text_threshold_chars()).thenReturn(threshold);
        DefaultAlgoliaPdfTextExtractor extractor = new DefaultAlgoliaPdfTextExtractor(
                this.resolverFactory, this.pdfTextExtractor, this.cryptoSupport, null, this.config, null);
        AlgoliaRequest realRequest = new AlgoliaRequest(PDF_PATH, null);
        realRequest.setPreview(preview);
        realRequest.addRecord(new AlgoliaRecord(PDF_PATH));
        realRequest.setExtenderSettings(new ExtenderSettings(settings, List.of()));
        when(this.pdfTextExtractor.extractText(this.asset)).thenReturn(text);
        when(this.asset.getMimeType()).thenReturn(MIME_TYPE_PDF);
        lenient().when(this.asset.getPath()).thenReturn(PDF_PATH);
        this.countWrites.clear();
        try (MockedStatic<AlgoliaUtil> util = mockStatic(AlgoliaUtil.class)) {
            util.when(() -> AlgoliaUtil.handleSplitRecordCount(anyInt(), anyString(), any(), anyBoolean(), any()))
                    .thenAnswer(invocation -> {
                        this.countWrites.add(invocation.getArgument(0) + ":" + invocation.getArgument(3));
                        return null;
                    });
            extractor.augmentAlgoliaRequest(realRequest, this.asset);
        }
        return realRequest;
    }

    private static List<String> idsOf(AlgoliaRequest request) {
        return request.getAlgoliaRecords().stream().map(AlgoliaRecord::getObjectID).toList();
    }

    @Test
    void testTurningOffSplitOversizedRecordsKeepsOneRecordAndWritesNoCount() {
        // U6 by configuration: a text that was split before is now kept whole, so the base record is what is saved.
        AlgoliaRequest request = this.extract(words(8), DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT,
                Map.of("wordSizeLimit", "2", "splitOversizedRecords", "false"), false);

        assertEquals(List.of(PDF_PATH), idsOf(request));
        assertTrue(request.getRetainedRecords().isEmpty());
        assertTrue(!request.isPdfTextSplittingAttempted());
        assertTrue(this.countWrites.isEmpty());
        assertEquals(4, request.getAlgoliaRecords().get(0).keySet().stream().filter(k -> k.startsWith("pdfText")).count(),
                "the text is still partitioned into numbered attributes");
    }

    @Test
    void testATextThatShrankBelowTheThresholdIsNoLongerSplit() {
        // U8: 6 words of 1,500 characters are 9,000 characters, under the 10,240 threshold.
        AlgoliaRequest request = this.extract(words(6), DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT,
                Map.of("wordSizeLimit", "2"), false);

        assertEquals(List.of(PDF_PATH), idsOf(request));
        assertTrue(!request.isPdfTextSplittingAttempted());
        assertTrue(this.countWrites.isEmpty());
    }

    @Test
    void testTheCountWrittenIsTheNumberOfChunksWhateverItWasBefore() {
        // U6 / U7: the same asset with a longer and then a shorter text.
        AlgoliaRequest longer = this.extract(words(8), DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT,
                Map.of("wordSizeLimit", "1"), false);
        assertEquals(8, longer.getAlgoliaRecords().size());
        assertEquals(List.of("8:false"), this.countWrites);

        AlgoliaRequest shorter = this.extract(words(8), DefaultAlgoliaPdfTextExtractor.RECORD_SIZE_LIMIT,
                Map.of("wordSizeLimit", "4"), false);
        assertEquals(2, shorter.getAlgoliaRecords().size());
        assertEquals(List.of("2:false"), this.countWrites);
    }

    @Test
    void testTheWordLimitDecidesTheNumberOfChunksAndANumberOfWordsWithinItIsNeverSplit() {
        // 8 words, 12,000 characters, over the threshold.
        assertEquals(8, this.extract(words(8), 10240, Map.of("wordSizeLimit", "1"), false).getAlgoliaRecords().size());
        assertEquals(4, this.extract(words(8), 10240, Map.of("wordSizeLimit", "2"), false).getAlgoliaRecords().size());
        assertEquals(2, this.extract(words(8), 10240, Map.of("wordSizeLimit", "4"), false).getAlgoliaRecords().size());
        // Characterisation: as many words as the limit is one text attribute, however long it is.
        AlgoliaRequest within = this.extract(words(8), 10240, Map.of("wordSizeLimit", "8"), false);
        assertEquals(List.of(PDF_PATH), idsOf(within));
        assertTrue(this.countWrites.isEmpty());
    }

    @Test
    void testTheSplitThresholdDecidesWhetherALongTextIsSplit() {
        assertEquals(8, this.extract(words(8), 10240, Map.of("wordSizeLimit", "1"), false).getAlgoliaRecords().size());
        assertEquals(List.of(PDF_PATH),
                idsOf(this.extract(words(8), 50000, Map.of("wordSizeLimit", "1"), false)));
        // A threshold under the 1,024 minimum is raised to it.
        assertEquals(List.of(PDF_PATH),
                idsOf(this.extract("short text of three", 10, Map.of("wordSizeLimit", "1"), false)));
    }

    @Test
    void testOneWordMoreThanTheLimitMakesASecondChunkOfOneWord() {
        // Exact boundary: 3 words with a limit of 3 are one attribute, with a limit of 2 they are chunks of 2 and 1.
        String text = ("a" + "x".repeat(600) + " b" + "x".repeat(600) + " c" + "x".repeat(600));
        AlgoliaRequest atLimit = this.extract(text, 1024, Map.of("wordSizeLimit", "3"), false);
        assertEquals(List.of(PDF_PATH), idsOf(atLimit));

        AlgoliaRequest overLimit = this.extract(text, 1024, Map.of("wordSizeLimit", "2"), false);
        assertEquals(List.of(PDF_PATH + "_0", PDF_PATH + "_1"), idsOf(overLimit));
        assertEquals(2, ((String) overLimit.getAlgoliaRecords().get(0).get("pdfText")).split(" ").length);
        assertEquals(1, ((String) overLimit.getAlgoliaRecords().get(1).get("pdfText")).split(" ").length);
        assertEquals(List.of("2:false"), this.countWrites);
    }

    @Test
    void testTheCountIsWrittenForTheIndexOfTheRequest() {
        this.extract(words(8), 10240, Map.of("wordSizeLimit", "2"), true);
        assertEquals(List.of("4:true"), this.countWrites);

        this.extract(words(8), 10240, Map.of("wordSizeLimit", "2"), false);
        assertEquals(List.of("4:false"), this.countWrites);
    }

    @Test
    void testEveryChunkKeepsThePathAndOnlyItsOwnTextPartition() {
        AlgoliaRequest request = this.extract(words(8), 10240, Map.of("wordSizeLimit", "2"), false);

        for (AlgoliaRecord chunk : request.getAlgoliaRecords()) {
            assertEquals(PDF_PATH, chunk.get("path"));
            assertTrue(chunk.get("pdfText") instanceof String);
            assertTrue(chunk.keySet().stream().noneMatch(k -> k.matches("pdfText\\d+")), chunk.keySet().toString());
        }
        // Chunk n carries words 2n and 2n+1.
        assertTrue(((String) request.getAlgoliaRecords().get(3).get("pdfText")).startsWith("w6x"));
    }
}
