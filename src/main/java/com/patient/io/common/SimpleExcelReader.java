package com.patient.io.common;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 纯 Java 零依赖轻量级 Excel (.xlsx) 与 CSV 解析器
 * 与 {@link SimpleExcelExporter} 配套使用，支持 Microsoft Excel、WPS、Numbers 导出的标准 .xlsx 文件，
 * 完整支持共享字符串 (sharedStrings)、内联字符串 (inlineStr)、日期序列号还原、稀疏列定位与 CSV 兼容。
 */
public final class SimpleExcelReader {

    private static final int MAX_ENTRY_BYTES = 20 * 1024 * 1024; // 单个 XML 最大 20MB，防 Zip Bomb
    private static final int MAX_ROWS = 2000;
    private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);

    private SimpleExcelReader() {
    }

    /**
     * 读取结果中的单行数据（保留原始 Excel 行号，从 1 开始）
     */
    public static class SheetRow {
        private final int rowNum;
        private final List<String> cells;

        public SheetRow(int rowNum, List<String> cells) {
            this.rowNum = rowNum;
            this.cells = cells;
        }

        public int getRowNum() {
            return rowNum;
        }

        public List<String> getCells() {
            return cells;
        }

        public String getCell(int colIndex) {
            if (colIndex < 0 || colIndex >= cells.size()) {
                return "";
            }
            String v = cells.get(colIndex);
            return v == null ? "" : v.trim();
        }

        public boolean isBlank() {
            for (String c : cells) {
                if (c != null && !c.trim().isEmpty()) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * 根据文件名自动选择解析 .xlsx 或 .csv
     */
    public static List<SheetRow> read(InputStream inputStream, String filename) throws IOException {
        if (inputStream == null) {
            throw new IllegalArgumentException("文件内容不能为空");
        }
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT).trim();
        if (lower.endsWith(".csv")) {
            return readCsv(inputStream);
        }
        if (lower.endsWith(".xlsx")) {
            return readXlsx(inputStream);
        }
        if (lower.endsWith(".xls")) {
            throw new IllegalArgumentException("暂不支持旧版 .xls 格式，请使用下载的 .xlsx 模板或在 Excel/WPS 中另存为 .xlsx 后上传");
        }
        throw new IllegalArgumentException("仅支持 .xlsx 或 .csv 格式的文件");
    }

    /**
     * 解析标准 OpenXML (.xlsx) 第一个工作表
     */
    public static List<SheetRow> readXlsx(InputStream inputStream) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        try (ZipInputStream zis = new ZipInputStream(inputStream, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    String name = normalizeZipPath(entry.getName());
                    if (isNeededEntry(name)) {
                        entries.put(name, readEntryBytes(zis));
                    }
                }
                zis.closeEntry();
            }
        } catch (IOException e) {
            throw new IOException("无法解析 .xlsx 文件，请确认文件未损坏且为标准 Excel 格式", e);
        }

        String sheetPath = resolveFirstSheetPath(entries);
        byte[] sheetBytes = entries.get(sheetPath);
        if (sheetBytes == null) {
            // 回退查找任意 worksheet
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                if (e.getKey().startsWith("xl/worksheets/sheet") && e.getKey().endsWith(".xml")) {
                    sheetBytes = e.getValue();
                    break;
                }
            }
        }
        if (sheetBytes == null) {
            throw new IOException("Excel 文件中未找到有效的工作表数据");
        }

        List<String> sharedStrings = parseSharedStrings(entries.get("xl/sharedStrings.xml"));
        Set<Integer> dateStyleIndices = parseDateStyles(entries.get("xl/styles.xml"));
        return parseSheet(sheetBytes, sharedStrings, dateStyleIndices);
    }

    /**
     * 解析 CSV 文件（自动识别 UTF-8 / GBK）
     */
    public static List<SheetRow> readCsv(InputStream inputStream) throws IOException {
        byte[] allBytes = readAllBytesLimited(inputStream);
        String text = decodeCsvText(allBytes);
        List<SheetRow> result = new ArrayList<>();

        List<String> currentRow = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean inQuotes = false;
        int rowNum = 1;

        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cell.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    currentRow.add(cell.toString().trim());
                    cell.setLength(0);
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(cell.toString().trim());
                    cell.setLength(0);
                    result.add(new SheetRow(rowNum++, currentRow));
                    if (result.size() > MAX_ROWS) {
                        throw new IOException("单次导入最多支持 " + MAX_ROWS + " 行数据，请分批上传");
                    }
                    currentRow = new ArrayList<>();
                } else {
                    cell.append(ch);
                }
            }
        }
        if (cell.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(cell.toString().trim());
            result.add(new SheetRow(rowNum, currentRow));
        }
        return result;
    }

    private static String decodeCsvText(byte[] bytes) {
        if (bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB
                && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        if (!utf8.contains("\uFFFD")) {
            return utf8;
        }
        return new String(bytes, Charset.forName("GBK"));
    }

    private static boolean isNeededEntry(String name) {
        return name.equals("xl/sharedStrings.xml")
                || name.equals("xl/styles.xml")
                || name.equals("xl/workbook.xml")
                || name.equals("xl/_rels/workbook.xml.rels")
                || (name.startsWith("xl/worksheets/") && name.endsWith(".xml"));
    }

    private static String normalizeZipPath(String path) {
        String p = path.replace('\\', '/');
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        return p;
    }

    private static byte[] readEntryBytes(ZipInputStream zis) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int len;
        while ((len = zis.read(buf)) != -1) {
            total += len;
            if (total > MAX_ENTRY_BYTES) {
                throw new IOException("Excel 文件内容过大，超过安全限制");
            }
            baos.write(buf, 0, len);
        }
        return baos.toByteArray();
    }

    private static byte[] readAllBytesLimited(InputStream is) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int len;
        while ((len = is.read(buf)) != -1) {
            total += len;
            if (total > MAX_ENTRY_BYTES) {
                throw new IOException("上传文件内容过大，超过安全限制");
            }
            baos.write(buf, 0, len);
        }
        return baos.toByteArray();
    }

    private static String resolveFirstSheetPath(Map<String, byte[]> entries) {
        byte[] wbBytes = entries.get("xl/workbook.xml");
        byte[] relsBytes = entries.get("xl/_rels/workbook.xml.rels");
        if (wbBytes == null || relsBytes == null) {
            return "xl/worksheets/sheet1.xml";
        }
        try {
            Document wbDoc = parseXml(wbBytes);
            NodeList sheets = wbDoc.getElementsByTagNameNS("*", "sheet");
            if (sheets.getLength() == 0) {
                sheets = wbDoc.getElementsByTagName("sheet");
            }
            if (sheets.getLength() == 0) {
                return "xl/worksheets/sheet1.xml";
            }
            Element firstSheet = (Element) sheets.item(0);
            String rId = firstSheet.getAttribute("r:id");
            if (rId == null || rId.isEmpty()) {
                rId = firstSheet.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id");
            }
            if (rId == null || rId.isEmpty()) {
                return "xl/worksheets/sheet1.xml";
            }

            Document relsDoc = parseXml(relsBytes);
            NodeList rels = relsDoc.getElementsByTagNameNS("*", "Relationship");
            if (rels.getLength() == 0) {
                rels = relsDoc.getElementsByTagName("Relationship");
            }
            for (int i = 0; i < rels.getLength(); i++) {
                Element rel = (Element) rels.item(i);
                if (rId.equals(rel.getAttribute("Id"))) {
                    String target = normalizeZipPath(rel.getAttribute("Target"));
                    if (!target.startsWith("xl/")) {
                        target = "xl/" + target;
                    }
                    return target;
                }
            }
        } catch (Exception ignored) {
            // 回退默认路径
        }
        return "xl/worksheets/sheet1.xml";
    }

    private static List<String> parseSharedStrings(byte[] bytes) {
        List<String> list = new ArrayList<>();
        if (bytes == null) {
            return list;
        }
        try {
            Document doc = parseXml(bytes);
            NodeList siList = doc.getElementsByTagNameNS("*", "si");
            if (siList.getLength() == 0) {
                siList = doc.getElementsByTagName("si");
            }
            for (int i = 0; i < siList.getLength(); i++) {
                Element si = (Element) siList.item(i);
                list.add(extractTextFromElement(si));
            }
        } catch (Exception ignored) {
            // 容错处理
        }
        return list;
    }

    private static Set<Integer> parseDateStyles(byte[] bytes) {
        Set<Integer> dateStyles = new HashSet<>();
        if (bytes == null) {
            return dateStyles;
        }
        try {
            Document doc = parseXml(bytes);
            Map<Integer, String> customNumFmts = new HashMap<>();
            NodeList numFmts = doc.getElementsByTagNameNS("*", "numFmt");
            if (numFmts.getLength() == 0) {
                numFmts = doc.getElementsByTagName("numFmt");
            }
            for (int i = 0; i < numFmts.getLength(); i++) {
                Element el = (Element) numFmts.item(i);
                String idStr = el.getAttribute("numFmtId");
                String code = el.getAttribute("formatCode");
                if (idStr != null && !idStr.isEmpty()) {
                    try {
                        customNumFmts.put(Integer.parseInt(idStr), code);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }

            NodeList cellXfsList = doc.getElementsByTagNameNS("*", "cellXfs");
            if (cellXfsList.getLength() == 0) {
                cellXfsList = doc.getElementsByTagName("cellXfs");
            }
            if (cellXfsList.getLength() > 0) {
                Element cellXfs = (Element) cellXfsList.item(0);
                NodeList children = cellXfs.getChildNodes();
                int xfIdx = 0;
                for (int i = 0; i < children.getLength(); i++) {
                    Node node = children.item(i);
                    if (node.getNodeType() == Node.ELEMENT_NODE && "xf".equals(localName(node))) {
                        Element xf = (Element) node;
                        String numFmtIdStr = xf.getAttribute("numFmtId");
                        if (numFmtIdStr != null && !numFmtIdStr.isEmpty()) {
                            try {
                                int numFmtId = Integer.parseInt(numFmtIdStr);
                                if (isDateFormat(numFmtId, customNumFmts.get(numFmtId))) {
                                    dateStyles.add(xfIdx);
                                }
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        xfIdx++;
                    }
                }
            }
        } catch (Exception ignored) {
            // 容错处理
        }
        return dateStyles;
    }

    private static boolean isDateFormat(int numFmtId, String formatCode) {
        if ((numFmtId >= 14 && numFmtId <= 22)
                || (numFmtId >= 27 && numFmtId <= 36)
                || (numFmtId >= 45 && numFmtId <= 47)
                || (numFmtId >= 50 && numFmtId <= 58)) {
            return true;
        }
        if (formatCode == null || formatCode.trim().isEmpty()) {
            return false;
        }
        // 去掉 [颜色/语言] 与 "..." 文本字面量
        String cleaned = formatCode.replaceAll("\\[[^\\]]*\\]", "")
                .replaceAll("\"[^\"]*\"", "")
                .toLowerCase(Locale.ROOT);
        return cleaned.contains("yyyy") || cleaned.contains("yy")
                || (cleaned.contains("m") && cleaned.contains("d"))
                || cleaned.contains("年") || cleaned.contains("月");
    }

    private static List<SheetRow> parseSheet(byte[] sheetBytes, List<String> sharedStrings, Set<Integer> dateStyleIndices) throws IOException {
        List<SheetRow> rows = new ArrayList<>();
        try {
            Document doc = parseXml(sheetBytes);
            NodeList rowNodes = doc.getElementsByTagNameNS("*", "row");
            if (rowNodes.getLength() == 0) {
                rowNodes = doc.getElementsByTagName("row");
            }
            if (rowNodes.getLength() > MAX_ROWS) {
                throw new IOException("单次导入最多支持 " + MAX_ROWS + " 行数据，请分批上传");
            }
            for (int i = 0; i < rowNodes.getLength(); i++) {
                Element rowEl = (Element) rowNodes.item(i);
                int rowNum = i + 1;
                String rAttr = rowEl.getAttribute("r");
                if (rAttr != null && !rAttr.isEmpty()) {
                    try {
                        rowNum = Integer.parseInt(rAttr);
                    } catch (NumberFormatException ignored) {
                    }
                }

                List<String> cells = new ArrayList<>();
                NodeList children = rowEl.getChildNodes();
                int sequentialCol = 0;
                for (int j = 0; j < children.getLength(); j++) {
                    Node node = children.item(j);
                    if (node.getNodeType() != Node.ELEMENT_NODE || !"c".equals(localName(node))) {
                        continue;
                    }
                    Element cellEl = (Element) node;
                    String cellRef = cellEl.getAttribute("r");
                    int colIdx = (cellRef != null && !cellRef.isEmpty()) ? parseColIndex(cellRef) : sequentialCol;
                    sequentialCol = colIdx + 1;

                    while (cells.size() <= colIdx) {
                        cells.add("");
                    }
                    cells.set(colIdx, extractCellValue(cellEl, sharedStrings, dateStyleIndices));
                }
                rows.add(new SheetRow(rowNum, cells));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("解析工作表 XML 失败：" + e.getMessage(), e);
        }
        return rows;
    }

    private static String extractCellValue(Element cellEl, List<String> sharedStrings, Set<Integer> dateStyleIndices) {
        String type = cellEl.getAttribute("t");
        if ("inlineStr".equals(type)) {
            NodeList children = cellEl.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                Node n = children.item(i);
                if (n.getNodeType() == Node.ELEMENT_NODE && "is".equals(localName(n))) {
                    return extractTextFromElement((Element) n);
                }
            }
            return "";
        }

        String rawVal = getDirectChildText(cellEl, "v");
        if (rawVal == null) {
            return "";
        }

        if ("s".equals(type)) {
            try {
                int idx = Integer.parseInt(rawVal.trim());
                return (idx >= 0 && idx < sharedStrings.size()) ? sharedStrings.get(idx) : "";
            } catch (NumberFormatException e) {
                return "";
            }
        }
        if ("b".equals(type)) {
            return "1".equals(rawVal.trim()) ? "true" : "false";
        }
        if ("str".equals(type) || "e".equals(type)) {
            return rawVal;
        }

        // 数值或日期序列号
        String styleAttr = cellEl.getAttribute("s");
        if (styleAttr != null && !styleAttr.isEmpty()) {
            try {
                int styleIdx = Integer.parseInt(styleAttr);
                if (dateStyleIndices.contains(styleIdx)) {
                    String formatted = tryExcelSerialToDate(rawVal.trim());
                    if (formatted != null) {
                        return formatted;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }

        return normalizeNumberString(rawVal.trim());
    }

    public static String tryExcelSerialToDate(String numericText) {
        try {
            double serial = Double.parseDouble(numericText);
            if (serial >= 1 && serial < 2958466) { // 1900 ~ 9999 年
                long days = (long) Math.floor(serial);
                return EXCEL_EPOCH.plusDays(days).toString();
            }
        } catch (NumberFormatException ignored) {
        }
        return null;
    }

    private static String normalizeNumberString(String raw) {
        if (raw.isEmpty()) {
            return "";
        }
        try {
            BigDecimal bd = new BigDecimal(raw);
            bd = bd.stripTrailingZeros();
            if (bd.scale() < 0) {
                bd = bd.setScale(0);
            }
            return bd.toPlainString();
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    private static String getDirectChildText(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE && tagName.equals(localName(n))) {
                return n.getTextContent();
            }
        }
        return null;
    }

    private static String extractTextFromElement(Element el) {
        StringBuilder sb = new StringBuilder();
        NodeList tNodes = el.getElementsByTagNameNS("*", "t");
        if (tNodes.getLength() == 0) {
            tNodes = el.getElementsByTagName("t");
        }
        if (tNodes.getLength() > 0) {
            for (int i = 0; i < tNodes.getLength(); i++) {
                sb.append(tNodes.item(i).getTextContent());
            }
            return sb.toString();
        }
        return el.getTextContent() == null ? "" : el.getTextContent();
    }

    private static int parseColIndex(String cellRef) {
        int col = 0;
        for (int i = 0; i < cellRef.length(); i++) {
            char ch = cellRef.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return Math.max(0, col - 1);
    }

    private static String localName(Node node) {
        String local = node.getLocalName();
        if (local != null) {
            return local;
        }
        String name = node.getNodeName();
        int idx = name.indexOf(':');
        return idx >= 0 ? name.substring(idx + 1) : name;
    }

    private static Document parseXml(byte[] bytes) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        // 防止 XXE 注入
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        DocumentBuilder builder = factory.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(bytes));
    }
}
