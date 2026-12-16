import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
public class DumpShip2 {
  public static void main(String[] args) throws Exception {
    String out = args[0];
    StringBuilder all = new StringBuilder();
    for (int i = 1; i < args.length; i++) {
      String path = args[i];
      all.append("\n===== ").append(new File(path).getName()).append(" =====\n");
      String lower = path.toLowerCase();
      if (lower.endsWith(".docx")) {
        try (XWPFDocument doc = new XWPFDocument(new FileInputStream(path));
             XWPFWordExtractor ex = new XWPFWordExtractor(doc)) {
          all.append(ex.getText());
        }
        continue;
      }
      try (FileInputStream in = new FileInputStream(path); Workbook wb = WorkbookFactory.create(in)) {
        DataFormatter fmt = new DataFormatter();
        for (int s = 0; s < Math.min(wb.getNumberOfSheets(), 2); s++) {
          Sheet sheet = wb.getSheetAt(s);
          all.append("--- ").append(sheet.getSheetName()).append(" ---\n");
          int shown = 0;
          for (Row row : sheet) {
            if (row == null) continue;
            StringBuilder sb = new StringBuilder();
            boolean any = false;
            int cols = Math.min(Math.max(row.getLastCellNum(), 0), 12);
            for (int c = 0; c < cols; c++) {
              Cell cell = row.getCell(c);
              String v = cell == null ? "" : fmt.formatCellValue(cell).replace('\n',' ').trim();
              if (!v.isEmpty()) { any = true; sb.append(c).append(':').append(v).append(" | "); }
            }
            if (any) { all.append('R').append(row.getRowNum()).append(' ').append(sb).append('\n'); shown++; }
            if (shown >= 8) { all.append("...\n"); break; }
          }
        }
      }
    }
    Files.writeString(Path.of(out), all.toString(), StandardCharsets.UTF_8);
  }
}