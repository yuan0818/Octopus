package io.yuan.octopus.scenario.testing;

import static io.yuan.octopus.scenario.testing.IrValidator.require;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import javax.xml.stream.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.web.multipart.MultipartFile;

/** Extracts bounded text without retaining files or following document links. */
public final class PlanningDocuments {
    public static final int MAX_BYTES=5*1024*1024, MAX_CHARS=30000, MAX_TOTAL_CHARS=80000, MAX_FILES=6;
    private static final Set<String> TEXT=Set.of("txt","md","markdown","json","yaml","yml","csv","tsv","xml","log");
    public record Document(String name,long size,String content) {}
    private PlanningDocuments() {}

    public static List<Document> validate(List<Document> documents) {
        if(documents==null) return List.of();
        require(documents.size()<=MAX_FILES,"每次对话最多添加 6 个文件");
        int total=0;
        for(var d:documents) {
            require(d!=null && d.name()!=null && !d.name().isBlank() && d.name().length()<=200
                    && d.size()>0 && d.size()<=MAX_BYTES && d.content()!=null && !d.content().isBlank()
                    && d.content().length()<=MAX_CHARS && d.content().indexOf('\0')<0,"附件内容无效或超过限制");
            total+=d.content().length();
        }
        require(total<=MAX_TOTAL_CHARS,"附件文字总量超过 80000 字，请精简文件");
        return List.copyOf(documents);
    }

    public static Document extract(MultipartFile file) {
        require(file!=null && !file.isEmpty(),"文件为空，请选择包含文字的文件");
        require(file.getSize()<=MAX_BYTES,"单个文件不能超过 5 MB");
        String name=Optional.ofNullable(file.getOriginalFilename()).orElse("document.txt")
                .replace('\\','/').replaceAll("^.*/","").replaceAll("[\\p{Cntrl}]","");
        require(!name.isBlank() && name.length()<=200,"文件名无效或过长");
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        require(TEXT.contains(ext) || Set.of("pdf","docx").contains(ext),"不支持此格式，请上传 PDF、DOCX、Markdown、TXT、JSON、YAML、CSV 或 XML 文本");
        try(var input=file.getInputStream()) {
            byte[] bytes=input.readNBytes(MAX_BYTES+1);
            require(bytes.length<=MAX_BYTES,"单个文件不能超过 5 MB");
            String content=switch(ext) {
                case "pdf" -> pdf(bytes);
                case "docx" -> docx(bytes);
                default -> StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            };
            content=content.replace("\uFEFF","").strip();
            require(!content.isBlank(),"未提取到文字；扫描版 PDF 或图片请先转为文本");
            require(content.length()<=MAX_CHARS,"单个文件文字超过 30000 字，请拆分或精简后上传");
            var document=new Document(name,bytes.length,content);
            validate(List.of(document));return document;
        } catch(CharacterCodingException e) {
            throw new IllegalArgumentException("文本文件必须使用 UTF-8 编码");
        } catch(IOException | XMLStreamException e) {
            throw new IllegalArgumentException("无法读取文件，请确认文件未损坏、未加密且格式正确");
        }
    }

    private static String pdf(byte[] bytes) throws IOException {
        try(var document=Loader.loadPDF(bytes)) {
            require(!document.isEncrypted(),"请先解除 PDF 加密再上传");
            require(document.getNumberOfPages()<=150,"PDF 最多支持 150 页，请拆分后上传");
            var writer=new LimitedWriter();
            new PDFTextStripper().writeText(document,writer);
            return writer.toString();
        }
    }

    private static String docx(byte[] bytes) throws IOException,XMLStreamException {
        byte[] body=null; int total=0,entries=0;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry()) {
                require(++entries<=1000,"DOCX 包含过多内容，请精简文件");
                byte[] data=zip.readNBytes(8*1024*1024-total+1);total+=data.length;
                require(total<=8*1024*1024,"DOCX 解压后过大，请精简文件");
                if("word/document.xml".equals(entry.getName())) body=data;
            }
        }
        require(body!=null,"DOCX 中缺少正文");
        var factory=XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD,false);
        factory.setProperty("javax.xml.stream.isSupportingExternalEntities",false);
        factory.setXMLResolver((a,b,c,d)->{throw new XMLStreamException("External resources are disabled");});
        var reader=factory.createXMLStreamReader(new ByteArrayInputStream(body));
        var writer=new LimitedWriter(); boolean text=false;
        try {
            while(reader.hasNext()) {
                int event=reader.next();
                require(event!=XMLStreamConstants.DTD,"DOCX 不支持外部实体或 DTD");
                if(event==XMLStreamConstants.START_ELEMENT) {
                    String tag=reader.getLocalName();
                    if("t".equals(tag)) text=true;
                    else if(Set.of("tab","br").contains(tag)) writer.write(" ");
                } else if(event==XMLStreamConstants.END_ELEMENT) {
                    if("t".equals(reader.getLocalName())) text=false;
                    if("p".equals(reader.getLocalName())) writer.write("\n");
                    if("tc".equals(reader.getLocalName())) writer.write("\t");
                } else if(text && (event==XMLStreamConstants.CHARACTERS || event==XMLStreamConstants.CDATA)) writer.write(reader.getText());
            }
        } finally { reader.close(); }
        return writer.toString();
    }

    private static final class LimitedWriter extends Writer {
        private final StringBuilder text=new StringBuilder();
        @Override public void write(char[] chars,int offset,int count) {
            require(text.length()+count<=MAX_CHARS,"单个文件文字超过 30000 字，请拆分或精简后上传");
            text.append(chars,offset,count);
        }
        @Override public void flush() {}
        @Override public void close() {}
        @Override public String toString() { return text.toString(); }
    }
}
