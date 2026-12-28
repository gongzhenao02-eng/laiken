package com.laiken.orders;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Component
final class ExcelReader {
    private static final int MAX_FILE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_EXPANDED_BYTES = 24 * 1024 * 1024;
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_CHARS = 20_000;

    String read(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new ApiException(400, "EMPTY_EXCEL", "请上传非空的 Excel 文件");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new ApiException(413, "EXCEL_TOO_LARGE", "Excel 文件不能超过 8 MiB");
        }
        try {
            switch (FileMagic.valueOf(bytes)) {
                case OOXML -> checkArchive(bytes);
                case OLE2 -> { /* Legacy XLS is an OLE compound document. */ }
                default -> throw invalidWorkbook();
            }
            try (Workbook book = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
                return extract(book);
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // Parser exceptions can contain workbook data. Keep it out of responses and logs.
            throw invalidWorkbook();
        }
    }

    // Count actual decompressed bytes before POI materializes the workbook in memory.
    private void checkArchive(byte[] bytes) throws IOException {
        Set<String> names = new HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            byte[] buffer = new byte[8192];
            int total = 0;
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!names.add(entry.getName())) {
                    throw invalidWorkbook();
                }
                if (names.size() > MAX_ENTRIES) {
                    throw new ApiException(413, "EXCEL_TOO_LARGE", "Excel 压缩包条目不能超过 512 个");
                }
                int length;
                while ((length = zip.read(buffer)) != -1) {
                    total += length;
                    if (total > MAX_EXPANDED_BYTES) {
                        throw new ApiException(413, "EXCEL_TOO_LARGE", "Excel 解压后不能超过 24 MiB");
                    }
                }
            }
        }
        if (!names.contains("[Content_Types].xml") || !names.contains("xl/workbook.xml")) {
            throw invalidWorkbook();
        }
    }

    private String extract(Workbook book) {
        DataFormatter formatter = new DataFormatter(Locale.CHINA);
        StringBuilder output = new StringBuilder();
        for (int i = 0; i < book.getNumberOfSheets(); i++) {
            if (book.isSheetHidden(i) || book.isSheetVeryHidden(i)) continue;
            Sheet sheet = book.getSheetAt(i);
            boolean firstRow = true;
            for (Row row : sheet) {
                if (row.getZeroHeight()) continue;
                boolean firstCell = true;
                for (Cell cell : row) {
                    int column = cell.getColumnIndex();
                    if (sheet.isColumnHidden(column)) continue;
                    String letter = CellReference.convertNumToColString(column);
                    int number = row.getRowNum() + 1;
                    if (cell.getCellType() == CellType.FORMULA || cell.getCellType() == CellType.ERROR) {
                        throw new ApiException(422, "UNSUPPORTED_CELL", "第 " + (i + 1) + " 张工作表的 "
                                + letter + number + " 含公式或错误值，请核对后粘贴为值再上传");
                    }
                    String value = formatter.formatCellValue(cell);
                    if (value.isBlank()) continue;
                    if (firstRow) {
                        output.append("工作表 ");
                        appendQuoted(output, sheet.getSheetName());
                        output.append('\n');
                        firstRow = false;
                    }
                    if (firstCell) {
                        output.append(number);
                        firstCell = false;
                    }
                    output.append('\t').append(letter).append('=');
                    appendQuoted(output, value);
                    if (output.length() >= MAX_CHARS) { // Reserve the row's terminating newline.
                        throw new ApiException(413, "EXCEL_TOO_LARGE", "Excel 可见内容及行列标记超过 20000 字符，请拆分上传");
                    }
                }
                if (!firstCell) output.append('\n');
            }
        }
        if (output.isEmpty()) {
            throw new ApiException(422, "NO_EXCEL_DATA", "Excel 中没有可读取的可见数据");
        }
        return output.toString();
    }

    private void appendQuoted(StringBuilder out, String value) {
        out.append('"').append(JsonStringEncoder.getInstance().quoteAsString(value)).append('"');
    }

    private ApiException invalidWorkbook() {
        return new ApiException(422, "INVALID_EXCEL", "无法读取 Excel，请上传完整且未加密的 .xls 或 .xlsx 文件");
    }
}
