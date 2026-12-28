# /// script
# requires-python = ">=3.11,<3.14"
# dependencies = ["rapidocr-onnxruntime==1.4.4", "pillow>=11"]
# ///
"""Optional loopback OCR worker. Only normalized images, no files, URLs or credentials."""
import io
import os
from http.server import BaseHTTPRequestHandler, HTTPServer

from PIL import Image
from rapidocr_onnxruntime import RapidOCR


class Worker(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(15)

    def log_message(self, *args):
        pass

    def do_POST(self):
        if self.path != "/ocr" or self.headers.get("Content-Type") != "application/octet-stream":
            self.send_error(400)
            return
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 8 * 1024 * 1024:
                raise ValueError()
            data = self.rfile.read(size)
            with Image.open(io.BytesIO(data), formats=["JPEG"]) as image:
                if max(image.size) > 2048:
                    raise ValueError()
                image.verify()
            rows, _ = engine(data)
            response = "\n".join(row[1] for row in rows or []).encode()
        except Exception:
            self.send_error(422)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(response)))
        self.end_headers()
        self.wfile.write(response)


if __name__ == "__main__":
    port = int(os.getenv("RAG_OCR_PORT", "17861"))
    if not 1024 <= port <= 65535:
        raise SystemExit("Invalid RAG_OCR_PORT")
    engine = RapidOCR(intra_op_num_threads=2, inter_op_num_threads=1)
    with HTTPServer(("127.0.0.1", port), Worker) as server:
        print(f"RapidOCR listening on 127.0.0.1:{port}", flush=True)
        server.serve_forever()
