package com.patient.io.common;

import com.patient.io.config.PermissionRules;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class SimpleExcelReaderTest {

    @Test
    void roundTripWithSimpleExcelExporter() throws Exception {
        SimpleExcelExporter exporter = new SimpleExcelExporter("病患批量导入模板");
        exporter.addRow(Arrays.asList("住院号*", "病患姓名*", "所属病区*", "床位号*", "性别", "年龄", "留置管路", "入院日期*"));
        exporter.addRow(Arrays.asList("ZY202611009", "李四", "7#7A眼科病房", "02床", "女", "63", "留置导尿管、PICC置管", "2026-11-30"));
        byte[] xlsxBytes = exporter.exportToBytes();

        List<SimpleExcelReader.SheetRow> rows = SimpleExcelReader.read(new ByteArrayInputStream(xlsxBytes), "template.xlsx");
        assertEquals(2, rows.size());
        assertEquals("住院号*", rows.get(0).getCell(0));
        assertEquals("ZY202611009", rows.get(1).getCell(0));
        assertEquals("李四", rows.get(1).getCell(1));
        assertEquals("留置导尿管、PICC置管", rows.get(1).getCell(6));
        assertEquals("2026-11-30", rows.get(1).getCell(7));
    }

    @Test
    void parsesSharedStringsSparseCellsAndExcelDates() throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            putEntry(zos, "xl/workbook.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">" +
                    "<sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
            putEntry(zos, "xl/_rels/workbook.xml.rels",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>" +
                    "</Relationships>");
            putEntry(zos, "xl/sharedStrings.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
                    "<si><t>住院号</t></si>" +
                    "<si><r><t>王</t></r><r><t>五</t></r></si>" +
                    "</sst>");
            putEntry(zos, "xl/styles.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
                    "<cellXfs count=\"2\"><xf numFmtId=\"0\"/><xf numFmtId=\"14\"/></cellXfs>" +
                    "</styleSheet>");
            putEntry(zos, "xl/worksheets/sheet1.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>" +
                    "<row r=\"1\"><c r=\"A1\" t=\"s\"><v>0</v></c><c r=\"C1\" t=\"s\"><v>1</v></c><c r=\"D1\" s=\"1\"><v>46356</v></c><c r=\"E1\"><v>58.0</v></c></row>" +
                    "</sheetData></worksheet>");
        }

        List<SimpleExcelReader.SheetRow> rows = SimpleExcelReader.read(new ByteArrayInputStream(baos.toByteArray()), "excel.xlsx");
        assertEquals(1, rows.size());
        SimpleExcelReader.SheetRow row = rows.get(0);
        assertEquals(1, row.getRowNum());
        assertEquals("住院号", row.getCell(0));
        assertEquals("", row.getCell(1)); // B1 稀疏空列
        assertEquals("王五", row.getCell(2)); // 富文本 sharedString
        assertEquals("2026-11-30", row.getCell(3)); // Excel 日期序列号 46356 -> 2026-11-30
        assertEquals("58", row.getCell(4)); // 整数去掉 .0
    }

    @Test
    void parsesUtf8BomCsvWithQuotes() throws Exception {
        String csv = "\uFEFF住院号*,病患姓名*,临床诊断\r\nZY001,张三,\"高血压, 2型糖尿病\"\r\n";
        List<SimpleExcelReader.SheetRow> rows = SimpleExcelReader.read(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), "patients.csv");
        assertEquals(2, rows.size());
        assertEquals("住院号*", rows.get(0).getCell(0));
        assertEquals("高血压, 2型糖尿病", rows.get(1).getCell(2));
    }

    @Test
    void permissionRulesMatchImportEndpoints() {
        assertEquals("patient:create", PermissionRules.resolve("POST", "/v1/patients/import"));
        assertEquals("patient:view", PermissionRules.resolve("GET", "/v1/patients/import-template"));
    }

    private void putEntry(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }
}
