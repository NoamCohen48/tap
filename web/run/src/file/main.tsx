import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { FilePage, headline } from "./FilePage";
import { unpack } from "./record";
import "./file.css";

const root = createRoot(document.getElementById("root")!);
const packed = document.getElementById("record")!.textContent;

function say(text: string) {
  root.render(<p className="empty">{text}</p>);
}

if (!("DecompressionStream" in window)) say("This browser is too old to show the run. Any browser from 2023 on can.");
else {
  unpack(packed).then(
    (record) => {
      document.title = headline(record);
      root.render(
        <StrictMode>
          <FilePage record={record} />
        </StrictMode>,
      );
    },
    () => say("The run in this file cannot be read. The file may be cut off: copy it again."),
  );
}
