package com.laiken.orders;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ExcelReaderTest {
    private final ExcelReader reader = new ExcelReader();

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesVisibleDataCoordinatesAndDisplayFormats(boolean legacy) throws IOException {
        try (Workbook workbook = legacy ? new HSSFWorkbook() : new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("采购单");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("商品");
            header.createCell(2).setCellValue("数量");
            Row order = sheet.createRow(2);
            order.createCell(0).setCellValue("小番茄\n特级\t\"红\"");
            order.createCell(1).setCellValue("不可发送的隐藏数据");
            sheet.setColumnHidden(1, true);
            order.createCell(2).setCellValue(12.5);
            Cell sku = order.createCell(3);
            sku.setCellValue(35);
            sku.setCellStyle(format(workbook, "00000"));
            Cell date = order.createCell(26);
            date.setCellValue(LocalDate.of(2026, 12, 28));
            date.setCellStyle(format(workbook, "yyyy-mm-dd"));
            Row hidden = sheet.createRow(4);
            hidden.createCell(0).setCellFormula("1+1");
            hidden.setZeroHeight(true);
            workbook.createSheet("内部").createRow(0).createCell(0).setCellValue("秘密");
            workbook.setSheetVisibility(1, SheetVisibility.HIDDEN);
            workbook.createSheet("内部2").createRow(0).createCell(0).setCellValue("秘密");
            workbook.setSheetVisibility(2, SheetVisibility.VERY_HIDDEN);
            workbook.createSheet("备注").createRow(9).createCell(2).setCellValue("明天送达");

            assertEquals("工作表 \"采购单\"\n"
                    + "1\tA=\"商品\"\tC=\"数量\"\n"
                    + "3\tA=\"小番茄\\n特级\\t\\\"红\\\"\"\tC=\"12.5\"\tD=\"00035\"\tAA=\"2026-12-28\"\n"
                    + "工作表 \"备注\"\n10\tC=\"明天送达\"\n", reader.read(serialize(workbook)));
        }
    }

    @Test
    void rejectsVisibleFormulasInsteadOfUsingStaleCachedValues() throws IOException {
        try (Workbook workbook = new XSSFWorkbook()) {
            Row row = workbook.createSheet().createRow(2);
            row.createCell(0).setCellValue("苹果");
            row.createCell(1).setCellFormula("3+1");
            byte[] bytes = serialize(workbook);
            assertTrue(rejected(bytes, 422, "UNSUPPORTED_CELL").getMessage().contains("B3"));
        }
    }

    @Test
    void rejectsBlankWorkbooksAndInvalidFiles() throws IOException {
        try (Workbook workbook = new HSSFWorkbook()) {
            workbook.createSheet().createRow(0).createCell(0).setCellValue("  ");
            byte[] bytes = serialize(workbook);
            rejected(bytes, 422, "NO_EXCEL_DATA");
        }
        rejected(new byte[0], 400, "EMPTY_EXCEL");
        rejected(new byte[]{'P', 'K', 3, 4, 0, 0, 0, 0}, 422, "INVALID_EXCEL");
        rejected("renamed.txt".getBytes(), 422, "INVALID_EXCEL");
        rejected(new byte[8 * 1024 * 1024 + 1], 413, "EXCEL_TOO_LARGE");
    }

    @Test
    void rejectsExcessiveExpansionBeforeLoadingWorkbook() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("xl/workbook.xml"));
            byte[] block = new byte[8192];
            for (int i = 0; i <= 24 * 1024 * 1024 / block.length; i++) zip.write(block);
        }
        rejected(out.toByteArray(), 413, "EXCEL_TOO_LARGE");
    }

    @Test
    void rejectsOversizeOutputWithoutReturningPartialRows() throws IOException {
        try (Workbook workbook = new HSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("订单");
            sheet.createRow(0).createCell(0).setCellValue("苹果");
            sheet.createRow(1).createCell(0).setCellValue("果".repeat(20_000));
            byte[] bytes = serialize(workbook);
            rejected(bytes, 413, "EXCEL_TOO_LARGE");
        }
    }

    private ApiException rejected(byte[] bytes, int status, String code) {
        ApiException e = assertThrows(ApiException.class, () -> reader.read(bytes));
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        return e;
    }

    private static CellStyle format(Workbook workbook, String pattern) {
        CellStyle style = workbook.createCellStyle();
        style.setDataFormat(workbook.createDataFormat().getFormat(pattern));
        return style;
    }

    private static byte[] serialize(Workbook workbook) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        workbook.write(out);
        return out.toByteArray();
    }
}
