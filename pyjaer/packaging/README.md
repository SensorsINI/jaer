# pyjaer

`pyjaer` launches [jAER](https://jaerproject.org), sends its remote-control commands, and reads the events jAER publishes as NumPy arrays.

jAER stays a desktop app. This package does not include jAER and does not import PyTorch. Install jAER **3.9.0** or newer first ([install guide](https://jaerproject.org/install/)). Python 3.11 or newer. The only dependency is NumPy.

## Install

```bash
uv pip install pyjaer
```

## Try it

A camera has to be open in jAER, or a recording has to be playing.

```python
import pyjaer

jaer = pyjaer.launch()     # starts the installed jAER if it is not already running
events = jaer.events()     # NumPy array, fields t, x, y, p
jaer.quit()
```

The command list, shared-memory frames, and the virtual-environment steps are in the [pyjaer README](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md).
