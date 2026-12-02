import os, subprocess, sys, time, unittest, urllib.request
from pathlib import Path

class PortTest(unittest.TestCase):
    def test_configured_port_serves_map(self):
        root = Path(__file__).resolve().parent
        port = '18886'
        env = dict(os.environ, DATOM_MAPS_PORT=port)
        process = subprocess.Popen([sys.executable, '-u', 'serve.py'], cwd=root, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        try:
            for _ in range(80):
                if process.poll() is not None:
                    self.fail('server exited before listening: ' + process.stderr.read().decode())
                try:
                    with urllib.request.urlopen('http://127.0.0.1:' + port + '/maps/', timeout=0.3) as r:
                        self.assertEqual(r.status, 200)
                        return
                except OSError:
                    time.sleep(0.1)
            self.fail('server did not listen on configured port')
        finally:
            process.terminate()
            try: process.wait(timeout=5)
            except subprocess.TimeoutExpired: process.kill(); process.wait()
            process.stderr.close()

if __name__ == '__main__': unittest.main()
