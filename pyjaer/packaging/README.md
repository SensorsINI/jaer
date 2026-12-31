# pyjaer

`pyjaer` is the lightweight companion to [jAER](https://jaerproject.org). It launches jAER, sends its remote-control commands, and reads the events jAER publishes as NumPy arrays. For offline training, `pyjaer.reader` opens an `.aedat4` recording, including jAER LBEV event bins.

jAER stays a desktop app. This package does not include jAER and does not import PyTorch. For live use, install the matching [jAER **3.10.1** desktop application](https://jaerproject.org/install/). Offline reads work without jAER. Python 3.11 or newer. The live client depends on NumPy. Compressed recordings need `pyjaer[reader]`.

## Install

```bash
uv pip install pyjaer
uv pip install pyjaer[reader]
```

## Try it

A camera has to be open in jAER, or a recording has to be playing.

```python
import pyjaer

jaer = pyjaer.launch()     # starts the installed jAER if it is not already running
events = jaer.events()     # NumPy array, fields t, x, y, p
jaer.quit()
```

The command list, shared-memory frames, and the virtual-environment steps are in the [pyjaer README](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md). Version notes are in the [changelog](https://github.com/SensorsINI/jaer/blob/master/pyjaer/CHANGELOG.md).
