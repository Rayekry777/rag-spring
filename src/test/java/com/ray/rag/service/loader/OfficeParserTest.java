package com.ray.rag.service.loader;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.junit.jupiter.api.Test;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;

class OfficeParserTest {
    @Test void worksheetAndSlide() throws Exception {
        var out=new ByteArrayOutputStream();
        try (var book=new XSSFWorkbook()) {
            var sheet=book.createSheet("价格");
            var header=sheet.createRow(0);
            header.createCell(0).setCellValue("名称");
            header.createCell(2).setCellValue("金额");
            for (int i=1;i<=42;i++) sheet.createRow(i).createCell(0).setCellValue(i);
            book.write(out);
        }
        var rows=new XlsxParser().parse(new ByteArrayInputStream(out.toByteArray()),"价格.xlsx");
        assertEquals(2,rows.getPages().size());
        assertEquals("价格 · 41–43",rows.getPages().getLast().getSectionTitle());
        assertTrue(rows.getPages().getLast().getText().contains("名称 |  | 金额"));
        out.reset();
        try (var slides=new XMLSlideShow()) {
            slides.createSlide();
            var slide=slides.createSlide();
            slide.createTextBox().setText("销售");
            slide.createTable(1,1).getCell(0,0).setText("金额");
            slides.write(out);
        }
        var slide=new PptxParser().parse(new ByteArrayInputStream(out.toByteArray()),"销售.pptx");
        assertEquals(2,slide.getPages().getFirst().getPageNum());
        assertTrue(slide.getFullText().contains("金额"));
    }
}
