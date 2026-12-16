import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import java.io.FileInputStream;

public class DumpShip {
    public static void main(String[] args) throws Exception {
        for (String path : args) {
            System.out.println("\n===== " + path + " =====");
            String lower = path.toLowerCase();
            if (lower.endsWith(".docx")) {
                try (XWPFDocument doc = new XWPFDocument(new FileInputStream(path));
                     XWPFWordExtractor ex = new XWPFWordExtractor(doc)) {
                    System.out.println(ex.getText());
                }
                continue;
            }
            try (FileInputStream in = new FileInputStream(path);
                 Workbook wb = WorkbookFactory.create(in)) {
                DataFormatter fmt = new DataFormatter();
                int sheets = Math.min(wb.getNumberOfSheets(), 4);
                for (int s = 0; s < sheets; s++) {
                    Sheet sheet = wb.getSheetAt(s);
                    System.out.println("--- sheet " + sheet.getSheetName() + " last=" + sheet.getLastRowNum());
                    int shown = 0;
                    for (Row row : sheet) {
                        if (row == null) continue;
                        StringBuilder sb = new StringBuilder();
                        boolean any = false;
                        short last = row.getLastCellNum();
                        int cols = Math.min(last < 0 ? 0 : last, 18);
                        for (int c = 0; c < cols; c++) {
                            Cell cell = row.getCell(c);
                            String v = cell == null ? "" : fmt.formatCellValue(cell).replace('\n', ' ').trim();
                            if (!v.isEmpty()) {
                                any = true;
                                sb.append(c).append(':').append(v).append(" | ");
                            }
                        }
                        if (any) {
                            System.out.println("R" + row.getRowNum() + " " + sb);
                            shown++;
                        }
                        if (shown >= 18) {
                            System.out.println("... truncated at row " + row.getRowNum());
                            break;
                        }
                    }
                }
            }
        }
    }
}