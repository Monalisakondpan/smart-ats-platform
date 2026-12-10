# Evals and sample data

`resumes/` holds fictional resumes (made-up people, `example.com` emails) with clearly different
profiles. They are used to try search and AI analysis on realistic text, and by the evals that
measure how accurate the AI is. `make_pdf.py` turns a `.txt` into a simple one-page PDF:

```sh
python make_pdf.py resumes/farhan-backend.txt farhan-backend.pdf
```
