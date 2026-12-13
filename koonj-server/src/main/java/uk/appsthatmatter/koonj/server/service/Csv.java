package uk.appsthatmatter.koonj.server.service;

import java.io.IOException;
import java.io.Writer;

final class Csv {
    private Csv() {}

    static void row(Writer csv, Object... cells) throws IOException {
        for (int index = 0; index < cells.length; index++) {
            if (index > 0) csv.write(',');
            String value = cells[index] == null ? "" : cells[index].toString();
            String leading = value.stripLeading();
            csv.write('"');
            // Protect reports opened in spreadsheet software from formula-like paths or labels.
            if (!leading.isEmpty() && "=+-@".indexOf(leading.charAt(0)) >= 0) csv.write('\'');
            csv.write(value.replace("\"", "\"\""));
            csv.write('"');
        }
        csv.write("\r\n");
    }
}
