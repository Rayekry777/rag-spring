package com.ray.rag.service.loader;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.*;
import org.springframework.stereotype.Component;

import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;
import java.util.stream.Collectors;

/** Bound decompression before POI builds the in-memory document. */
abstract class OfficeParser implements DocumentParser {
    static void check(byte[] data) throws IOException {
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            byte[] buf = new byte[16384];
            int n, entries=0;
            long total=0;
            while (zip.getNextEntry()!=null) {
                if (++entries>5000) throw new IOException();
                while ((n=zip.read(buf))!=-1) {
                    total+=n;
                    if (total>100*1024*1024L) throw new IOException();
                }
            }
        }
    }

    abstract int read(InputStream in,List<ParseResult.PageContent> pages) throws IOException;
    public ParseResult parse(InputStream in,String name) {
        try {
            byte[] bytes=in.readAllBytes();
            check(bytes);
            var pages = new ArrayList<ParseResult.PageContent>();
            int count=read(new ByteArrayInputStream(bytes),pages);
            if (pages.isEmpty()) return ParseResult.failure("无有效文字或表格");
            return ParseResult.builder().success(true).pages(pages).totalPages(count).title(name).build();
        } catch (Exception e) { return ParseResult.failure("Office 文件损坏、加密或超限"); }
    }

    static void add(List<ParseResult.PageContent> pages,int page,String title,String text) {
        if (!text.isBlank()) pages.add(ParseResult.PageContent.builder().pageNum(page)
                .sectionTitle(title.substring(0,Math.min(title.length(),240))).text(text.strip()).build());
    }
}

@Component
class XlsxParser extends OfficeParser {
    public String supportedType() { return "XLSX"; }

    int read(InputStream in,List<ParseResult.PageContent> pages) throws IOException {
        try (var workbook=new XSSFWorkbook(in)) {
            DataFormatter format=new DataFormatter(Locale.ROOT);
            int cells=0;
            for (int i=0;i<workbook.getNumberOfSheets();i++) {
                if (workbook.isSheetHidden(i) || workbook.isSheetVeryHidden(i)) continue;
                Sheet sheet=workbook.getSheetAt(i);
                String header="";
                var lines=new ArrayList<String>();
                int start=0,last=0;
                for (Row row:sheet) {
                    if (row.getZeroHeight()) continue;
                    int width=row.getLastCellNum();
                    if (width>256 || (cells+=Math.max(width,0))>200000) throw new IOException();
                    var values=new ArrayList<String>();
                    for (int k=0;k<width;k++) {
                        var cell=row.getCell(k);
                        values.add(sheet.isColumnHidden(k) ? "" : cell!=null && cell.getCellType()==CellType.FORMULA
                                ? "="+cell.getCellFormula() : format.formatCellValue(cell));
                    }
                    if (values.stream().allMatch(String::isBlank)) continue;
                    if (lines.isEmpty()) {
                        start=row.getRowNum()+1;
                        if (!header.isEmpty()) lines.add(header);
                    }
                    last=row.getRowNum()+1;
                    String line=String.join(" | ",values);
                    if (header.isEmpty()) header=line;
                    lines.add(line);
                    if (lines.size()==40) {
                        add(pages,i+1,sheet.getSheetName()+" · "+start+"–"+last,String.join("\n",lines));
                        lines.clear();
                    }
                }
                add(pages,i+1,sheet.getSheetName()+" · "+start+"–"+last,String.join("\n",lines));
            }
            return workbook.getNumberOfSheets();
        }
    }
}

@Component
class PptxParser extends OfficeParser {
    public String supportedType() { return "PPTX"; }

    private void collect(List<XSLFShape> shapes,List<String> lines) {
        for (var shape:shapes) {
            if (shape instanceof XSLFTextShape text) lines.add(text.getText());
            else if (shape instanceof XSLFGroupShape group) collect(group.getShapes(),lines);
            else if (shape instanceof XSLFTable table) {
                for (var row:table.getRows()) lines.add(row.getCells().stream()
                        .map(XSLFTableCell::getText).collect(Collectors.joining(" | ")));
            }
        }
    }

    int read(InputStream in,List<ParseResult.PageContent> pages) throws IOException {
        try (var deck=new XMLSlideShow(in)) {
            int i=0;
            for (var slide:deck.getSlides()) {
                i++;
                if (slide.isHidden()) continue;
                var lines=new ArrayList<String>();
                collect(slide.getShapes(),lines);
                add(pages,i,Objects.requireNonNullElse(slide.getTitle(),"幻灯片 "+i),String.join("\n",lines));
            }
            return i;
        }
    }
}
