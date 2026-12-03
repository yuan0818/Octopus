package io.yuan.octopus.scenario.testing;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.mock;

class PlanningDocumentsTest {
    private MockMultipartFile file(String name,byte[] bytes) { return new MockMultipartFile("file",name,"application/octet-stream",bytes); }
    private byte[] docx(String xml) throws IOException {
        var out=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));zip.write(xml.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
        }
        return out.toByteArray();
    }
    @Test void multipartUploadReturnsActualTextAndSafeDisplayName() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new OrderedFlowPlanningController(mock(OrderedFlowPlanningService.class)))
                .setControllerAdvice(new ContextApiErrors()).build();
        mvc.perform(multipart("/api/business-testing/ordered-flows/documents").file(file("../需求.md","# 订单\n先登录，再创建订单".getBytes(StandardCharsets.UTF_8))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("需求.md"))
                .andExpect(jsonPath("$.content").value("# 订单\n先登录，再创建订单"));
        mvc.perform(multipart("/api/business-testing/ordered-flows/documents").file(file("bad.exe",new byte[]{1})))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").exists());
    }
    @Test void extractsPdfTextAndRejectsScanWithoutText() throws Exception {
        var out=new ByteArrayOutputStream();
        try(var pdf=new PDDocument()) {
            var page=new PDPage();pdf.addPage(page);
            try(var text=new PDPageContentStream(pdf,page)) {
                text.beginText();text.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),12);
                text.newLineAtOffset(20,700);text.showText("Login before creating an order.");text.endText();
            }
            pdf.save(out);
        }
        assertTrue(PlanningDocuments.extract(file("requirements.pdf",out.toByteArray())).content().contains("Login before creating an order."));
        out.reset();try(var pdf=new PDDocument()) {pdf.addPage(new PDPage());pdf.save(out);}
        assertThrows(IllegalArgumentException.class,()->PlanningDocuments.extract(file("scan.pdf",out.toByteArray())));
    }
    @Test void extractsDocxParagraphsAndNeverResolvesExternalEntities() throws Exception {
        var text=PlanningDocuments.extract(file("需求.docx",docx("<w:document xmlns:w='urn:word'><w:body><w:p><w:r><w:t>先登录</w:t></w:r></w:p><w:p><w:r><w:t>再下单</w:t></w:r></w:p></w:body></w:document>"))).content();
        assertEquals("先登录\n再下单",text);
        var attack=docx("<!DOCTYPE x [<!ENTITY secret SYSTEM 'file:///etc/passwd'>]><w:document xmlns:w='urn:word'><w:p><w:t>&secret;</w:t></w:p></w:document>");
        assertThrows(IllegalArgumentException.class,()->PlanningDocuments.extract(file("external.docx",attack)));
    }
    @Test void rejectsCorruptBinaryOversizeAndExcessiveExtractedText() {
        for(var upload:List.of(file("empty.txt",new byte[0]), file("bad.txt",new byte[]{(byte)0xff}),
                file("fake.pdf","not a pdf".getBytes(StandardCharsets.UTF_8)),file("nul.txt",new byte[]{0,65}),
                file("large.txt",new byte[PlanningDocuments.MAX_BYTES+1]),file("long.md","x".repeat(30001).getBytes(StandardCharsets.UTF_8))))
            assertThrows(IllegalArgumentException.class,()->PlanningDocuments.extract(upload),upload.getOriginalFilename());
    }
    @Test void boundsDocxDecompressionAndCombinedConversationFiles() throws Exception {
        var compressed=docx("x".repeat(8*1024*1024+1));
        assertThrows(IllegalArgumentException.class,()->PlanningDocuments.extract(file("compressed.docx",compressed)));
        var document=new PlanningDocuments.Document("test.txt",30000,"x".repeat(30000));
        assertThrows(IllegalArgumentException.class,()->PlanningDocuments.validate(Collections.nCopies(3,document)));
        assertThrows(IllegalArgumentException.class,()->PlanningDocuments.validate(Collections.nCopies(7,new PlanningDocuments.Document("x.txt",1,"x"))));
    }
}
