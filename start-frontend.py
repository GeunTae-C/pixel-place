from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


class FrontendRequestHandler(SimpleHTTPRequestHandler):
    # 콘솔의 텍스트 선택이 응답을 막거나 요청 URL이 로그에 남는 것을 방지
    def log_message(self, format, *args):
        pass


if __name__ == "__main__":
    frontend = Path(__file__).resolve().with_name("frontend")
    handler = partial(FrontendRequestHandler, directory=frontend)
    try:
        server = ThreadingHTTPServer(("127.0.0.1", 3000), handler)
    except OSError as error:
        raise SystemExit(f"Cannot start frontend on 127.0.0.1:3000 ({error})") from error
    with server:
        print("Frontend: http://localhost:3000/")
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
